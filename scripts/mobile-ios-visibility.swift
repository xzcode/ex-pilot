import Foundation
import Vision
import Darwin

// Read the original simulator PNG. This tool does not crop, redraw, or modify the image.
struct TextLine: Codable {
    let text: String
    let confidence: Float
    let x: Double
    let y: Double
    let width: Double
    let height: Double
    var midY: Double { y + height / 2 }
}

struct VisibilityReport: Codable {
    let language: String
    let valid: Bool
    let checks: [String: Bool]
    let recognizedText: [TextLine]
}

func normalized(_ value: String) -> String {
    value.lowercased().filter { $0.isLetter || $0.isNumber }
}

do {
    guard CommandLine.arguments.count == 3, ["en", "zh-Hans"].contains(CommandLine.arguments[2]) else {
        throw NSError(domain: "MobileVisibility", code: 1,
                      userInfo: [NSLocalizedDescriptionKey: "Usage: mobile-ios-visibility IMAGE.png en|zh-Hans"])
    }
    let language = CommandLine.arguments[2]
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.recognitionLanguages = language == "zh-Hans" ? ["zh-Hans", "en-US"] : ["en-US"]
    request.usesLanguageCorrection = false
    let handler = VNImageRequestHandler(url: URL(fileURLWithPath: CommandLine.arguments[1]), options: [:])
    try handler.perform([request])
    let lines: [TextLine] = (request.results ?? []).compactMap { observation in
        guard let candidate = observation.topCandidates(1).first else { return nil }
        let box = observation.boundingBox
        return TextLine(text: candidate.string, confidence: candidate.confidence,
                        x: Double(box.origin.x), y: Double(box.origin.y), width: Double(box.width), height: Double(box.height))
    }
    let heading = language == "en" ? "connections" : "连接"
    let cta = language == "en" ? "saveandconnect" : "保存并连接"
    // The large dedicated title is required: EX Pilot in the explanatory paragraph is insufficient.
    let brand = lines.contains { normalized($0.text) == "expilot" && $0.confidence >= 0.6
        && $0.height >= 0.023 && $0.midY > 0.45 && $0.midY < 0.85 }
    let page = lines.contains { normalized($0.text) == heading && $0.confidence >= 0.6 && $0.midY > 0.72 }
    let action = lines.contains { normalized($0.text) == cta && $0.confidence >= 0.6 && $0.midY < 0.55 }
    let banner = lines.contains { line in
        let value = normalized(line.text)
        return ["readyforapple", "appleintelligence", "personalintelligence", "intelligencesystem", "apple智能"]
            .contains { value.contains($0) }
    }
    let checks = ["brandTitle": brand, "pageTitle": page, "localizedCTA": action, "systemBannerClear": !banner]
    let report = VisibilityReport(language: language, valid: checks.values.allSatisfy { $0 },
                                  checks: checks, recognizedText: lines)
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
    FileHandle.standardOutput.write(try encoder.encode(report))
    FileHandle.standardOutput.write(Data("\n".utf8))
} catch {
    FileHandle.standardError.write(Data(("Visibility analysis failed: " + error.localizedDescription + "\n").utf8))
    exit(1)
}
