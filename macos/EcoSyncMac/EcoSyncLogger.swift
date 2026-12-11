import Foundation

struct EcoSyncLogEntry: Identifiable {
    let id = UUID()
    let timestamp: String
    let category: String
    let message: String

    var formatted: String {
        "[\(timestamp)] [\(category)] \(message)"
    }
}

enum EcoSyncLogger {
    private static let lock = NSLock()
    private static var entries: [EcoSyncLogEntry] = []
    private static let maxEntries = 50
    static var onNewEntry: (@Sendable () -> Void)?

    private static let formatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds, .withTimeZone]
        f.timeZone = .current
        return f
    }()

    static func log(_ category: String, _ message: String) {
        let ts = formatter.string(from: Date())
        let entry = EcoSyncLogEntry(timestamp: ts, category: category, message: message)
        print(entry.formatted)
        fflush(stdout)

        lock.withLock {
            entries.append(entry)
            if entries.count > maxEntries {
                entries.removeFirst(entries.count - maxEntries)
            }
        }
        onNewEntry?()
    }

    static func recentEvents() -> [EcoSyncLogEntry] {
        lock.withLock { entries }
    }
}
