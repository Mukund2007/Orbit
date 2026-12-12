import Foundation
import os

struct EcoSyncLogEntry: Identifiable {
    let id = UUID()
    let timestamp: String
    let category: String
    let message: String
    let isPublic: Bool

    init(timestamp: String, category: String, message: String, isPublic: Bool = false) {
        self.timestamp = timestamp
        self.category = category
        self.message = message
        self.isPublic = isPublic
    }

    var formatted: String {
        "[\(timestamp)] [\(category)] \(message)"
    }
}

enum EcoSyncLogger {
    private static let lock = NSLock()
    private static var entries: [EcoSyncLogEntry] = []
    private static let maxEntries = 50
    private static var loggers: [String: Logger] = [:]
    static var onNewEntry: (@Sendable () -> Void)?

    private static let formatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds, .withTimeZone]
        f.timeZone = .current
        return f
    }()

    static func currentTimestamp() -> String {
        lock.withLock { formatter.string(from: Date()) }
    }

    static func logPublic(_ category: String, _ message: String) {
        log(category, message, isPublic: true)
    }

    static func log(_ category: String, _ message: String, isPublic: Bool = false) {
        let ts = formatter.string(from: Date())
        let entry = EcoSyncLogEntry(timestamp: ts, category: category, message: message, isPublic: isPublic)
        print(entry.formatted)
        fflush(stdout)

        let logger: Logger = lock.withLock {
            entries.append(entry)
            if entries.count > maxEntries {
                entries.removeFirst(entries.count - maxEntries)
            }
            if let existing = loggers[category] {
                return existing
            }
            let created = Logger(subsystem: "com.ecosync.mac", category: category)
            loggers[category] = created
            return created
        }
        if isPublic {
            logger.log("[\(category, privacy: .public)] \(message, privacy: .public)")
        } else {
            logger.log("[\(category, privacy: .public)] \(message, privacy: .private)")
        }
        onNewEntry?()
    }

    static func recentEvents() -> [EcoSyncLogEntry] {
        lock.withLock { entries }
    }
}
