package io.execvori.server;

import static org.junit.jupiter.api.Assertions.*;

import io.execvori.control.store.AttachmentStore;
import io.execvori.control.store.ExecutionStore;
import io.execvori.domain.Project;
import io.execvori.domain.Session;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class DocumentExtractionApiTest {
    @TempDir static Path directory;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("execvori.database.path", () -> directory.resolve("documents.db").toString());
    }
    @LocalServerPort int port;
    @Autowired ExecutionStore store;

    @Test void pdfWordAndExcelPreviewWithoutCreatingTasksOrStagedFiles() throws Exception {
        WebTestClient client = client();
        byte[] pdf = pdf(true, false);
        var extractedPdf = extract(client, "example.pdf", pdf)
                .expectStatus().isOk().expectBody(DocumentExtractionService.Preview.class).returnResult().getResponseBody();
        assertNotNull(extractedPdf);
        assertEquals("pdf", extractedPdf.format());
        assertEquals(AttachmentStore.sha256(pdf), extractedPdf.sha256());
        assertTrue(extractedPdf.text().contains("PDF review text"));

        byte[] word = word("Document review 中文", true);
        var extractedWord = extract(client, "example.docx", word)
                .expectStatus().isOk().expectBody(DocumentExtractionService.Preview.class).returnResult().getResponseBody();
        assertNotNull(extractedWord);
        assertTrue(extractedWord.text().contains("Document review 中文"));
        assertTrue(extractedWord.text().contains("table fixture"));

        byte[] excel = excel();
        var extractedExcel = extract(client, "example.xlsx", excel)
                .expectStatus().isOk().expectBody(DocumentExtractionService.Preview.class).returnResult().getResponseBody();
        assertNotNull(extractedExcel);
        assertTrue(extractedExcel.text().contains("A1=Revenue"));
        assertTrue(extractedExcel.text().contains("B1=123"));
        assertTrue(extractedExcel.text().contains("formula: =B1*2"));
        assertFalse(extractedExcel.text().contains("Hidden fixture"));
        assertTrue(extractedExcel.truncated());

        UUID project = UUID.randomUUID(), session = UUID.randomUUID(), other = UUID.randomUUID(), id = UUID.randomUUID();
        Instant now = Instant.now();
        store.createProject(new Project(project, "Document fixture", directory, now));
        store.createSession(new Session(session, project, "stub", now));
        store.createSession(new Session(other, project, "stub", now));
        var attachments = (AttachmentStore) store;
        assertTrue(attachments.listAttachments(session, 100, 0).isEmpty());
        attachments.stageAttachment(session, id, "example.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                AttachmentStore.sha256(word), word, now, new AttachmentStore.Limits(10485760,10485760,10485760,4));
        String path = "/api/v1/sessions/" + session + "/attachments/" + id + "/extract";
        client.post().uri(path).header("X-Content-SHA256", AttachmentStore.sha256(word))
                .exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.text").isEqualTo(extractedWord.text()).jsonPath("$.sha256").isEqualTo(extractedWord.sha256());
        client.post().uri("/api/v1/sessions/" + other + "/attachments/" + id + "/extract")
                .header("X-Content-SHA256", AttachmentStore.sha256(word)).exchange().expectStatus().isNotFound();
        client.post().uri(path).header("X-Content-SHA256", "0".repeat(64)).exchange().expectStatus().isBadRequest();
        client.get().uri("/api/v1/runs?sessionId="+session).exchange().expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
        assertEquals(1, attachments.listAttachments(session, 100, 0).size());
        assertArrayEquals(word, attachments.readAttachment(session, id).bytes());
    }

    @Test void malformedEncryptedEmptyUnsupportedAndOversizeInputsAreRefused() throws Exception {
        var client = client();
        extract(client, "broken.pdf", "not PDF".getBytes(StandardCharsets.UTF_8)).expectStatus().isBadRequest();
        extract(client, "scan.pdf", pdf(false, false)).expectStatus().isBadRequest();
        extract(client, "protected.pdf", pdf(true, true)).expectStatus().isBadRequest();
        extract(client, "unsafe.docx", archive("../not-extracted.txt")).expectStatus().isBadRequest();
        extract(client, "legacy.doc", new byte[]{1,2,3}).expectStatus().isBadRequest();
        client.post().uri("/api/v1/documents/extract?name=bad.pdf").contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-SHA256", "0".repeat(64)).bodyValue(pdf(true,false))
                .exchange().expectStatus().isBadRequest();
        // A raw endpoint must retain its own limit without raising the ordinary JSON body limit.
        byte[] oversize = new byte[DocumentExtractionService.MAX_FILE_BYTES + 1];
        extract(client, "large.pdf", oversize).expectStatus().isEqualTo(413);
    }

    @Test void longDocumentProducesAnExplicitlyBoundedExcerpt() throws Exception {
        String medium = "Long sample " + java.util.stream.IntStream.range(0, 1800).mapToObj(i -> java.util.UUID.nameUUIDFromBytes(Integer.toString(i).getBytes(StandardCharsets.UTF_8)).toString()).collect(java.util.stream.Collectors.joining(" "));
        var complete = extract(client(), "medium.docx", word(medium, false))
                .expectStatus().isOk().expectBody(DocumentExtractionService.Preview.class).returnResult().getResponseBody();
        assertNotNull(complete);
        assertFalse(complete.truncated());
        assertTrue(complete.text().length() > 32_768);
        assertEquals(medium, complete.text());
        var result = extract(client(), "long.docx", word("Long sample " + java.util.stream.IntStream.range(0, 4500).mapToObj(i -> java.util.UUID.nameUUIDFromBytes(Integer.toString(i).getBytes(StandardCharsets.UTF_8)).toString()).collect(java.util.stream.Collectors.joining(" ")), false))
                .expectStatus().isOk().expectBody(DocumentExtractionService.Preview.class).returnResult().getResponseBody();
        assertNotNull(result);
        assertTrue(result.truncated());
        assertTrue(result.text().length() <= DocumentExtractionWorker.MAX_TEXT_CHARS);
        assertTrue(result.text().startsWith("Long sample"));
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://127.0.0.1:"+port)
                .responseTimeout(Duration.ofSeconds(40)).build();
    }
    private WebTestClient.ResponseSpec extract(WebTestClient client, String name, byte[] bytes) {
        return client.post().uri(builder -> builder.path("/api/v1/documents/extract").queryParam("name",name).build())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Content-SHA256",AttachmentStore.sha256(bytes))
                .bodyValue(bytes).exchange();
    }

    private static byte[] pdf(boolean text, boolean encrypted) throws Exception {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var page = new PDPage(); document.addPage(page);
            if (text) try (var stream = new PDPageContentStream(document,page)) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
                stream.newLineAtOffset(60,700); stream.showText("PDF review text"); stream.endText();
            }
            if (encrypted) {
                var policy = new StandardProtectionPolicy("owner","user",new AccessPermission());
                policy.setEncryptionKeyLength(128); document.protect(policy);
            }
            document.save(output); return output.toByteArray();
        }
    }

    private static byte[] word(String text, boolean table) throws Exception {
        try (var document = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText(text);
            if (table) document.createTable(1,1).getRow(0).getCell(0).setText("table fixture");
            document.write(output); return output.toByteArray();
        }
    }
    private static byte[] excel() throws Exception {
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Visible");
            var row = sheet.createRow(0);
            row.createCell(0).setCellValue("Revenue");
            row.createCell(1).setCellValue(123);
            row.createCell(2).setCellFormula("B1*2");
            workbook.createSheet("Hidden").createRow(0).createCell(0).setCellValue("Hidden fixture");
            workbook.setSheetHidden(1,true);
            workbook.write(output); return output.toByteArray();
        }
    }
    private static byte[] archive(String name) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry(name)); zip.write("unsafe".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
        }
        return output.toByteArray();
    }
}
