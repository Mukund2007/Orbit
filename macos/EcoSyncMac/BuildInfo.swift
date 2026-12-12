import Foundation

enum BuildInfo {
    static var version: String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "0.1.0"
    }

    static var gitSha: String {
        let sha = (Bundle.main.object(forInfoDictionaryKey: "EcoSyncGitSHA") as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return (sha?.isEmpty == false) ? sha! : "dev"
    }
}
