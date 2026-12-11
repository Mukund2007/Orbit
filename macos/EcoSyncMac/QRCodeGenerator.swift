import Foundation
import CoreImage
import AppKit

enum QRCodeGenerator {
    static func encodePayload(_ payload: PairingQRPayload) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(payload)
        return String(decoding: data, as: UTF8.self)
    }

    static func generateCIImage(from text: String, scale: CGFloat = 10.0) -> CIImage? {
        guard let data = text.data(using: .utf8),
              let filter = CIFilter(name: "CIQRCodeGenerator") else {
            return nil
        }
        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))

        // Add white quiet zone around the QR code so detectors and cameras read it reliably
        let extent = scaled.extent
        let pad: CGFloat = 20
        let bg = CIImage(color: .white).cropped(to: CGRect(
            x: extent.minX - pad,
            y: extent.minY - pad,
            width: extent.width + pad * 2,
            height: extent.height + pad * 2
        ))
        return scaled.composited(over: bg)
    }

    static func generateNSImage(from text: String, scale: CGFloat = 10.0) -> NSImage? {
        guard let ciImage = generateCIImage(from: text, scale: scale) else { return nil }
        let rep = NSCIImageRep(ciImage: ciImage)
        let nsImage = NSImage(size: rep.size)
        nsImage.addRepresentation(rep)
        return nsImage
    }

    static func primaryWiFiIPv4() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var fallback: String?
        var ptr: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            if (flags & IFF_UP) != 0 && (flags & IFF_LOOPBACK) == 0,
               let addr = current.pointee.ifa_addr,
               addr.pointee.sa_family == UInt8(AF_INET) {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let name = String(cString: current.pointee.ifa_name)
                    let ip = String(cString: hostname)
                    if name == "en0" {
                        return ip
                    }
                    if fallback == nil {
                        fallback = ip
                    }
                }
            }
            ptr = current.pointee.ifa_next
        }
        return fallback
    }
}
