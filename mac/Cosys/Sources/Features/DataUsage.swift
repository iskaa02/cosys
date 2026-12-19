import Darwin
import Foundation

/// Bytes through a network interface since boot, from the routing table's if_msghdr2. Apps get these cut to
/// 32 bits (netstat sees the full count), so callers should add up wrapping deltas.
enum InterfaceCounters {
    static func bytes(_ name: String) -> (rx: UInt64, tx: UInt64)? {
        var mib: [Int32] = [CTL_NET, PF_ROUTE, 0, 0, NET_RT_IFLIST2, 0]
        var len = 0
        guard sysctl(&mib, 6, nil, &len, nil, 0) == 0, len > 0 else { return nil }
        var buf = [UInt8](repeating: 0, count: len)
        guard sysctl(&mib, 6, &buf, &len, nil, 0) == 0 else { return nil }
        let index = if_nametoindex(name)
        guard index != 0 else { return nil }
        var offset = 0
        return buf.withUnsafeBytes { raw -> (UInt64, UInt64)? in
            while offset + MemoryLayout<if_msghdr>.size <= len {
                let hdr = raw.load(fromByteOffset: offset, as: if_msghdr.self)
                if hdr.ifm_type == RTM_IFINFO2, offset + MemoryLayout<if_msghdr2>.size <= len {
                    let h2 = raw.loadUnaligned(fromByteOffset: offset, as: if_msghdr2.self)
                    if h2.ifm_index == index { return (h2.ifm_data.ifi_ibytes, h2.ifm_data.ifi_obytes) }
                }
                guard hdr.ifm_msglen > 0 else { break }
                offset += Int(hdr.ifm_msglen)
            }
            return nil
        }
    }
}
