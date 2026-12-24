import CoreVideo
import Foundation

/// 顶部黑边硬编码跑马灯屏蔽模式（同步自 Mac 端 `marquee_shield.py`）。
///
/// tvOS 在线播放使用系统 `AVPlayerViewController`，通过 `contentOverlayView` 贴合视频实际矩形绘制纯黑遮罩，
/// 不影响字幕与系统控制栏，也不会额外占用持续 CPU/GPU 解码开销。
enum MarqueeShieldMode: String, CaseIterable, Identifiable, Sendable {
    case auto = "auto"
    case mask7 = "mask_7"
    case mask10 = "mask_10"
    case mask14 = "mask_14"
    case off = "off"

    var id: String { rawValue }

    var menuTitle: String {
        switch self {
        case .auto: "自动识别并遮盖（推荐）"
        case .mask7: "顶部遮罩 · 窄（6.5%）"
        case .mask10: "顶部遮罩 · 中（10%）"
        case .mask14: "顶部遮罩 · 宽（13.5%）"
        case .off: "关闭"
        }
    }

    var shortLabel: String {
        switch self {
        case .auto: "自动"
        case .mask7: "窄 6.5%"
        case .mask10: "中 10%"
        case .mask14: "宽 13.5%"
        case .off: "关"
        }
    }

    var fixedTopPercent: Double? {
        switch self {
        case .mask7: 0.065
        case .mask10: 0.10
        case .mask14: 0.135
        case .auto, .off: nil
        }
    }
}

struct MarqueeDetection: Equatable, Sendable {
    let detected: Bool
    var topPct: Double = 0
    var bottomPct: Double = 0
    var hasBottomBar: Bool = false
    var sceneTooDark: Bool = false
    var reason: String = ""
}

enum MarqueeShieldAction: Equatable, Sendable {
    case none
    case mask(topPct: Double)
}

enum MarqueeShield {
    private struct RowStat {
        let darkRatio: Double
        let brightRatio: Double
        let vividRedRatio: Double
        let transitions: Int
        let meanLuma: Double
    }

    private static func rowStats(rgb: [UInt8], stride: Int, width: Int, y: Int) -> RowStat {
        let base = y * stride
        var dark = 0
        var bright = 0
        var vividRed = 0
        var lumaSum = 0
        var transitions = 0
        var prevState = 0 // -1=dark, 1=bright, 0=mid
        let step = width <= 480 ? 1 : 2
        var count = 0

        var x = 0
        while x < width {
            let idx = base + x * 3
            let r = Int(rgb[idx])
            let g = Int(rgb[idx + 1])
            let b = Int(rgb[idx + 2])
            let luma = (77 * r + 150 * g + 29 * b) >> 8
            lumaSum += luma
            count += 1

            let isVividRed = r >= 135 && (r - g) >= 65 && (r - b) >= 55
            if isVividRed { vividRed += 1 }
            let state: Int
            if luma <= 20 && max(r, max(g, b)) <= 26 {
                dark += 1
                state = -1
            } else if luma >= 115 || isVividRed {
                bright += 1
                state = 1
            } else {
                state = 0
            }
            if state != 0 && prevState != 0 && state != prevState {
                transitions += 1
            }
            if state != 0 { prevState = state }
            x += step
        }

        guard count > 0 else {
            return RowStat(darkRatio: 1, brightRatio: 0, vividRedRatio: 0, transitions: 0, meanLuma: 0)
        }
        let d = Double(count)
        return RowStat(
            darkRatio: Double(dark) / d,
            brightRatio: Double(bright) / d,
            vividRedRatio: Double(vividRed) / d,
            transitions: transitions,
            meanLuma: Double(lumaSum) / d
        )
    }

    /// 在纯视频区域的 RGB888 缩略缓冲上检测顶部黑边硬编码跑马灯。
    static func detectTopMarqueeRGB(_ rgb: [UInt8], width: Int, height: Int, stride: Int? = nil) -> MarqueeDetection {
        guard width >= 64, height >= 48 else {
            return MarqueeDetection(detected: false, reason: "too_small")
        }
        let rowStride = stride ?? (width * 3)
        guard rgb.count >= rowStride * height else {
            return MarqueeDetection(detected: false, reason: "short_buffer")
        }

        // 1. 中部正片亮度检查（排除黑屏片头/转场）
        let midStart = Int(Double(height) * 0.24)
        let midEnd = Int(Double(height) * 0.76)
        let midStep = max(1, (midEnd - midStart) / 12)
        var midLumaSum = 0.0
        var midVisibleSum = 0.0
        var midCount = 0
        var y = midStart
        while y < midEnd {
            let st = rowStats(rgb: rgb, stride: rowStride, width: width, y: y)
            midLumaSum += st.meanLuma
            midVisibleSum += 1.0 - st.darkRatio
            midCount += 1
            y += midStep
        }
        let avgMidLuma = midLumaSum / Double(max(1, midCount))
        let avgMidVisible = midVisibleSum / Double(max(1, midCount))
        if avgMidLuma < 8.5 && avgMidVisible < 0.22 {
            return MarqueeDetection(detected: false, sceneTooDark: true, reason: "dark_scene")
        }

        // 2. 扫描底部纯黑边高度（3.2% ~ 17.5%）
        let maxBarRows = max(4, Int(Double(height) * 0.18))
        var bottomBlackRows = 0
        for offset in 0..<maxBarRows {
            let row = height - 1 - offset
            let st = rowStats(rgb: rgb, stride: rowStride, width: width, y: row)
            if st.darkRatio >= 0.90 && st.brightRatio <= 0.03 {
                bottomBlackRows += 1
            } else {
                break
            }
        }
        let bottomPct = Double(bottomBlackRows) / Double(height)
        let hasBottomBar = bottomPct >= 0.032 && bottomPct <= 0.175

        // 3. 逐行扫描顶部 0..19%
        let scanRows = min(height / 4, max(8, Int(Double(height) * 0.19)))
        let stats = (0..<scanRows).map { rowStats(rgb: rgb, stride: rowStride, width: width, y: $0) }

        func isQuietBlack(_ st: RowStat) -> Bool {
            st.darkRatio >= 0.90 && st.brightRatio <= 0.02 && st.vividRedRatio <= 0.005
        }
        func isTextOnBlack(_ st: RowStat) -> Bool {
            let hasInk = st.brightRatio >= 0.012 || st.vividRedRatio >= 0.004
            let notSolidBright = st.brightRatio <= 0.65
            let hasStrokes = st.transitions >= 10 || (st.vividRedRatio >= 0.006 && st.transitions >= 6)
            return st.darkRatio >= 0.32 && hasInk && notSolidBright && hasStrokes
        }

        let minTextRows = max(3, Int((Double(height) * 0.014).rounded()))
        let textIndices = (0..<scanRows).filter { isTextOnBlack(stats[$0]) }
        guard textIndices.count >= minTextRows else {
            return MarqueeDetection(detected: false, bottomPct: bottomPct, hasBottomBar: hasBottomBar, reason: "no_marquee_text")
        }

        var bandRows = [textIndices[0]]
        for idx in textIndices.dropFirst() {
            if idx - bandRows[bandRows.count - 1] <= 3 {
                bandRows.append(idx)
            } else {
                break
            }
        }
        guard bandRows.count >= minTextRows else {
            return MarqueeDetection(detected: false, bottomPct: bottomPct, hasBottomBar: hasBottomBar, reason: "thin_text_band")
        }

        let bandTop = bandRows[0]
        let bandBottom = bandRows[bandRows.count - 1]
        guard Double(bandBottom) / Double(height) <= 0.165 else {
            return MarqueeDetection(detected: false, bottomPct: bottomPct, hasBottomBar: hasBottomBar, reason: "text_too_low")
        }

        let quietAbove = (0..<bandTop).reduce(0) { $0 + (isQuietBlack(stats[$1]) ? 1 : 0) }
        var contentStart = bandBottom + 1
        var quietBelow = 0
        while contentStart < scanRows && isQuietBlack(stats[contentStart]) {
            quietBelow += 1
            contentStart += 1
        }

        let avgTransitions = Double(bandRows.reduce(0) { $0 + stats[$1].transitions }) / Double(bandRows.count)
        let maxTransitions = bandRows.map { stats[$0].transitions }.max() ?? 0
        let hasVividRed = bandRows.contains { stats[$0].vividRedRatio >= 0.004 }
        let topPct = Double(contentStart) / Double(height)

        // 情况 A：存在对称底黑边且顶部文字带落在黑边范围内
        if hasBottomBar {
            let expectedTop = bottomBlackRows
            if bandBottom <= expectedTop + max(2, Int(Double(height) * 0.012)),
               (quietAbove >= 1 || quietBelow >= 1),
               (avgTransitions >= 12 || hasVividRed) {
                var finalTop = Double(max(contentStart, expectedTop)) / Double(height)
                if finalTop > bottomPct + 0.025 {
                    finalTop = min(bottomPct + 0.006, max(topPct, bottomPct))
                }
                finalTop = max(0.035, min(0.18, finalTop))
                return MarqueeDetection(
                    detected: true,
                    topPct: finalTop,
                    bottomPct: bottomPct,
                    hasBottomBar: true,
                    reason: "letterbox_marquee(tr=\(Int(avgTransitions.rounded())),red=\(hasVividRed ? 1 : 0))"
                )
            }
        }

        // 情况 B：无明显对称底黑边，要求上下黑边边界 + 明显文字跳变 + 下方确为正片画面
        if quietAbove >= 1 && quietBelow >= 1 && topPct >= 0.032 && topPct <= 0.155 {
            let belowEnd = min(height, contentStart + max(6, Int(Double(height) * 0.06)))
            var nonDarkSum = 0.0
            var belowCount = 0
            for row in contentStart..<belowEnd {
                nonDarkSum += 1.0 - rowStats(rgb: rgb, stride: rowStride, width: width, y: row).darkRatio
                belowCount += 1
            }
            let pictureBelow = (nonDarkSum / Double(max(1, belowCount))) >= 0.25
            let strongText = (avgTransitions >= 18 && maxTransitions >= 24) || (hasVividRed && avgTransitions >= 12)
            if pictureBelow && strongText {
                return MarqueeDetection(
                    detected: true,
                    topPct: max(0.035, min(0.16, topPct)),
                    bottomPct: bottomPct,
                    hasBottomBar: hasBottomBar,
                    reason: "top_strip_marquee(tr=\(Int(avgTransitions.rounded())),red=\(hasVividRed ? 1 : 0))"
                )
            }
        }

        return MarqueeDetection(detected: false, bottomPct: bottomPct, hasBottomBar: hasBottomBar, reason: "below_threshold")
    }

    static func computeAction(mode: MarqueeShieldMode, detection: MarqueeDetection?) -> MarqueeShieldAction {
        switch mode {
        case .off:
            return .none
        case .mask7, .mask10, .mask14:
            return .mask(topPct: mode.fixedTopPercent ?? 0.065)
        case .auto:
            guard let detection, detection.detected else { return .none }
            // 自动模式增加 0.2% 余量，盖住跑马灯底沿抗锯齿残边且尽量不侵入正片画面
            return .mask(topPct: min(0.185, detection.topPct + 0.002))
        }
    }

    /// 将 `CVPixelBuffer`（BGRA32）就近降采样为 `<= 480px` 宽的 RGB888 缓冲并执行检测。
    static func detectTopMarquee(pixelBuffer: CVPixelBuffer) -> MarqueeDetection {
        let format = CVPixelBufferGetPixelFormatType(pixelBuffer)
        guard format == kCVPixelFormatType_32BGRA || format == kCVPixelFormatType_32ARGB else {
            return MarqueeDetection(detected: false, reason: "unsupported_pixel_format")
        }
        CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly) }

        let srcW = CVPixelBufferGetWidth(pixelBuffer)
        let srcH = CVPixelBufferGetHeight(pixelBuffer)
        let srcStride = CVPixelBufferGetBytesPerRow(pixelBuffer)
        guard srcW >= 64, srcH >= 48, let base = CVPixelBufferGetBaseAddress(pixelBuffer) else {
            return MarqueeDetection(detected: false, reason: "empty_buffer")
        }

        let targetW = min(480, srcW)
        let targetH = max(90, min(270, Int((Double(targetW) * Double(srcH) / Double(max(1, srcW))).rounded())))
        var rgb = [UInt8](repeating: 0, count: targetW * targetH * 3)
        let ptr = base.assumingMemoryBound(to: UInt8.self)
        let isBGRA = (format == kCVPixelFormatType_32BGRA)

        for dy in 0..<targetH {
            let sy = min(srcH - 1, dy * srcH / targetH)
            let rowPtr = ptr.advanced(by: sy * srcStride)
            let dstRow = dy * targetW * 3
            for dx in 0..<targetW {
                let sx = min(srcW - 1, dx * srcW / targetW)
                let px = rowPtr.advanced(by: sx * 4)
                let out = dstRow + dx * 3
                if isBGRA {
                    rgb[out] = px[2]
                    rgb[out + 1] = px[1]
                    rgb[out + 2] = px[0]
                } else {
                    rgb[out] = px[1]
                    rgb[out + 1] = px[2]
                    rgb[out + 2] = px[3]
                }
            }
        }
        return detectTopMarqueeRGB(rgb, width: targetW, height: targetH, stride: targetW * 3)
    }
}
