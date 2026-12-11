import Foundation

enum EcoSyncLogger {
    private static let formatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds, .withTimeZone]
        f.timeZone = .current
        return f
    }()

    static func log(_ category: String, _ message: String) {
        let ts = formatter.string(from: Date())
        print("[\(ts)] [\(category)] \(message)")
        fflush(stdout)
    }
}
