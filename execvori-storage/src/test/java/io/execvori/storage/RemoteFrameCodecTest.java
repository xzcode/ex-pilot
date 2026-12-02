package io.execvori.storage;

import static io.execvori.control.remote.RemoteProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import io.execvori.domain.RunState;
import io.execvori.runtime.spi.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class RemoteFrameCodecTest {
    private final RemoteFrameCodec codec=new RemoteFrameCodec();
    @Test void knownTypedFramesHaveStableCanonicalRoundTripsIncludingUnicodeAndNullableExitCode() {
        for(Frame frame:List.of(Frame.event(1,new EventPayload.TextDelta("\"你好\"\n")),
                Frame.event(2,new EventPayload.ToolUpdated("id","file","running","detail","",null,false)),
                Frame.event(3,new EventPayload.Artifact("diff","text/plain","汉".repeat(65536),false,"remote fixture")),
                Frame.event(4,new EventPayload.ModelUsage(1,2,3,5,5)),
                Frame.approval(5,new RuntimeApproval("request","write","review bytes")),
                Frame.finished(6,RunState.SUCCEEDED,"stopped",true),Frame.uncertain(7,"lost cleanup"))) {
            assertEquals(frame,codec.decode(codec.encode(frame)));assertEquals(codec.encode(frame),codec.encode(codec.decode(codec.encode(frame))));
        }
    }
    @Test void duplicateUnknownCoercedMissingAndControlFieldsAreRejected() {
        String text=codec.encode(Frame.event(1,new EventPayload.TextDelta("safe")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text.replace("\"sequence\":1","\"sequence\":1,\"sequence\":1")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text.replace("\"text\":\"safe\"","\"text\":\"safe\",\"class\":\"java.lang.Runtime\"")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text.replace("\"text\":\"safe\"","\"text\":42")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text.replace("\"text\":\"safe\"","")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text.replace("\"cleanupConfirmed\":false","\"cleanupConfirmed\":\"false\"")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(text+" {}"));
        assertThrows(IllegalArgumentException.class,()->Frame.event(1,new EventPayload.RuntimeStarted("v",123,"thread","model")));
        assertThrows(IllegalArgumentException.class,()->Frame.event(1,new EventPayload.RunFinished(RunState.SUCCEEDED,"forged")));
        String usage=codec.encode(Frame.event(1,new EventPayload.ModelUsage(1,2,3,5,5)));
        assertThrows(IllegalArgumentException.class,()->codec.decode(usage.replace("\"turn\":1","\"turn\":1.5")));
        assertThrows(IllegalArgumentException.class,()->codec.decode(usage.replace("\"turn\":1,","")));
    }
    @Test void legacyApprovalWireRoundTripsAndRemoteFieldsCannotClaimTypedLocalReadAuthority() {
        String legacy = "{\"sequence\":1,\"kind\":\"APPROVAL\",\"eventType\":null,\"payload\":null,"
                + "\"approval\":{\"providerRequestId\":\"request\",\"operation\":\"localRead\",\"description\":\"Review local bytes\"},"
                + "\"result\":null,\"summary\":null,\"cleanupConfirmed\":false}";
        Frame expected = Frame.approval(1,new RuntimeApproval("request","localRead","Review local bytes"));
        assertEquals(expected,codec.decode(legacy));
        assertEquals(legacy,codec.encode(expected));

        var local = new RuntimeApproval("request","localRead","Review local bytes","read_file","notes.txt",true);
        assertEquals(legacy,codec.encode(Frame.approval(1,local)),"Local-only context is absent from the wire schema");
        var remote = codec.decode(codec.encode(Frame.approval(1,local))).approval();
        assertFalse(remote.localRead()); assertEquals("",remote.toolName()); assertEquals("",remote.resource());

        for (String fields : List.of("\"toolName\":\"read_file\"", "\"resource\":\"notes.txt\"", "\"localRead\":true",
                "\"toolName\":\"read_file\",\"resource\":\"notes.txt\",\"localRead\":true")) {
            String forged = legacy.replace("\"description\":\"Review local bytes\"",
                    "\"description\":\"Review local bytes\"," + fields);
            assertThrows(IllegalArgumentException.class,()->codec.decode(forged));
        }
        assertThrows(IllegalArgumentException.class,()->codec.decode(legacy.replace("\"operation\":\"localRead\",","")));
    }
    @Test void frameBytesAndApprovalIdentityAreBoundedBeforePersistence() {
        assertThrows(IllegalArgumentException.class,()->codec.encode(Frame.event(1,new EventPayload.TextDelta("汉".repeat(400000)))));
        assertThrows(IllegalArgumentException.class,()->Frame.approval(1,new RuntimeApproval("a".repeat(193),"write","description")));
        assertThrows(IllegalArgumentException.class,()->Frame.event(20001,new EventPayload.TextDelta("late")));
    }
    @Test void unpairedSurrogatesCannotBecomeLossyCanonicalEvidenceWhileUnicodePairsRemainValid() {
        String template=codec.encode(Frame.event(1,new EventPayload.TextDelta("safe")));
        for (String malformed:List.of("\uD800","\uD801","\uDC00","\uD800x","\uDC00\uD800")) {
            String escaped=malformed.chars().mapToObj(character->String.format("\\u%04x",character))
                    .collect(java.util.stream.Collectors.joining());
            assertThrows(IllegalArgumentException.class,()->codec.decode(template.replace("safe",escaped)));
            assertThrows(IllegalArgumentException.class,()->codec.decode(template.replace("safe",malformed)));
            assertThrows(IllegalArgumentException.class,()->codec.encode(Frame.event(1,new EventPayload.TextDelta(malformed))));
            assertThrows(IllegalArgumentException.class,()->codec.encode(Frame.approval(1,new RuntimeApproval("request","write",malformed))));
            assertThrows(IllegalArgumentException.class,()->codec.encode(Frame.finished(1,RunState.SUCCEEDED,malformed,true)));
        }
        Frame valid=Frame.event(1,new EventPayload.TextDelta("你好 \uD83D\uDE00"));
        assertEquals(valid,codec.decode(codec.encode(valid)));
        assertEquals(valid,codec.decode(template.replace("safe","你好 \\ud83d\\ude00")));
    }
}
