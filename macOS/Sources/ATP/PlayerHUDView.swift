import AppKit
import QuartzCore

// MARK: - 颜色与连续曲率圆角令牌（现代影院极简风）

enum ATPTheme {
    static let bg = NSColor(srgbRed: 8.0 / 255.0, green: 9.0 / 255.0, blue: 11.0 / 255.0, alpha: 1.0)
    static let bgSurface = NSColor(srgbRed: 19.0 / 255.0, green: 20.0 / 255.0, blue: 23.0 / 255.0, alpha: 1.0)
    static let text = NSColor(srgbRed: 245.0 / 255.0, green: 245.0 / 255.0, blue: 247.0 / 255.0, alpha: 1.0)
    static let textMuted = NSColor(srgbRed: 166.0 / 255.0, green: 170.0 / 255.0, blue: 181.0 / 255.0, alpha: 1.0)
    static let textDim = NSColor(srgbRed: 120.0 / 255.0, green: 126.0 / 255.0, blue: 140.0 / 255.0, alpha: 1.0)
    static let accent = NSColor(srgbRed: 245.0 / 255.0, green: 184.0 / 255.0, blue: 87.0 / 255.0, alpha: 1.0)
    static let accentHover = NSColor(srgbRed: 249.0 / 255.0, green: 200.0 / 255.0, blue: 120.0 / 255.0, alpha: 1.0)
    static let accentPressed = NSColor(srgbRed: 227.0 / 255.0, green: 163.0 / 255.0, blue: 65.0 / 255.0, alpha: 1.0)
    static let accentInk = NSColor(srgbRed: 18.0 / 255.0, green: 13.0 / 255.0, blue: 4.0 / 255.0, alpha: 1.0)
    static let ok = NSColor(srgbRed: 111.0 / 255.0, green: 207.0 / 255.0, blue: 138.0 / 255.0, alpha: 1.0)
    static let danger = NSColor(srgbRed: 240.0 / 255.0, green: 122.0 / 255.0, blue: 106.0 / 255.0, alpha: 1.0)
}

/// 内部装饰视图穿透点击事件，确保 NSButton 完整响应点击与悬停。
private final class PassThroughView: NSView {
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

private final class PassThroughStackView: NSStackView {
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

private final class PassThroughImageView: NSImageView {
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

private final class PassThroughTextField: NSTextField {
    override func hitTest(_ point: NSPoint) -> NSView? { nil }
}

/// 现代影院磨砂悬浮面板：统一深色底 tint + 均匀 1pt 细 hairline + 柔和投影（连续曲率 .continuous）。
final class LiquidGlassPanelView: NSView {
    private let effectView = NSVisualEffectView()
    private let tintLayer = CALayer()
    private let cornerRadiusValue: CGFloat

    init(cornerRadius: CGFloat = 16.0, tintAlpha: CGFloat = 0.64) {
        self.cornerRadiusValue = cornerRadius
        super.init(frame: .zero)
        wantsLayer = true
        layer?.masksToBounds = false
        layer?.shadowColor = NSColor.black.cgColor
        layer?.shadowOpacity = 0.46
        layer?.shadowRadius = 24
        layer?.shadowOffset = CGSize(width: 0, height: -8)

        effectView.material = .hudWindow
        effectView.blendingMode = .withinWindow
        effectView.state = .active
        effectView.appearance = NSAppearance(named: .darkAqua)
        effectView.wantsLayer = true
        effectView.layer?.cornerRadius = cornerRadius
        effectView.layer?.cornerCurve = .continuous
        effectView.layer?.masksToBounds = true
        effectView.layer?.borderWidth = 1.0
        effectView.layer?.borderColor = NSColor.white.withAlphaComponent(0.14).cgColor
        effectView.translatesAutoresizingMaskIntoConstraints = false
        addSubview(effectView)
        NSLayoutConstraint.activate([
            effectView.leadingAnchor.constraint(equalTo: leadingAnchor),
            effectView.trailingAnchor.constraint(equalTo: trailingAnchor),
            effectView.topAnchor.constraint(equalTo: topAnchor),
            effectView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])

        tintLayer.backgroundColor = NSColor(srgbRed: 14.0 / 255.0, green: 15.0 / 255.0, blue: 19.0 / 255.0, alpha: tintAlpha).cgColor
        tintLayer.cornerRadius = cornerRadius
        tintLayer.cornerCurve = .continuous
        effectView.layer?.addSublayer(tintLayer)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        tintLayer.frame = bounds
        CATransaction.commit()
    }
}

/// 零延迟悬停文字标签（穿透鼠标事件，贴近图标上/下方 8pt 居中浮现）。
final class HUDHoverPillView: NSView {
    private let labelField = PassThroughTextField(labelWithString: "")
    private var centerXConstraint: NSLayoutConstraint?
    private var yConstraint: NSLayoutConstraint?

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        layer?.backgroundColor = NSColor(srgbRed: 14.0 / 255.0, green: 15.0 / 255.0, blue: 19.0 / 255.0, alpha: 0.90).cgColor
        layer?.cornerRadius = 7.0
        layer?.cornerCurve = .continuous
        layer?.borderWidth = 1.0
        layer?.borderColor = NSColor.white.withAlphaComponent(0.14).cgColor
        layer?.shadowColor = NSColor.black.cgColor
        layer?.shadowOpacity = 0.42
        layer?.shadowRadius = 10
        layer?.shadowOffset = CGSize(width: 0, height: -4)
        translatesAutoresizingMaskIntoConstraints = false
        alphaValue = 0
        isHidden = true

        labelField.font = NSFont.systemFont(ofSize: 11.5, weight: .medium)
        labelField.textColor = ATPTheme.text
        labelField.alignment = .center
        labelField.lineBreakMode = .byTruncatingTail
        labelField.maximumNumberOfLines = 1
        labelField.drawsBackground = false
        labelField.isBezeled = false
        labelField.isEditable = false
        labelField.isSelectable = false
        labelField.translatesAutoresizingMaskIntoConstraints = false
        addSubview(labelField)

        NSLayoutConstraint.activate([
            labelField.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 9.0),
            labelField.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -9.0),
            labelField.topAnchor.constraint(equalTo: topAnchor, constant: 5.0),
            labelField.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -5.0),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    func show(text: String, anchor: NSView, in container: NSView, below: Bool) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, anchor.window != nil, anchor.window === container.window else {
            hide()
            return
        }
        labelField.stringValue = trimmed
        layoutSubtreeIfNeeded()

        let pillSize = fittingSize
        let anchorRect = anchor.convert(anchor.bounds, to: container)
        let minX: CGFloat = 12.0
        let maxX = max(minX, container.bounds.width - pillSize.width - 12.0)
        let desiredX = anchorRect.midX - pillSize.width / 2.0
        let clampedX = min(max(desiredX, minX), maxX)
        let desiredCenterX = clampedX + pillSize.width / 2.0

        // AppKit 非翻转坐标系：y 越大越靠上
        let anchorY = below
            ? (anchorRect.minY - 8.0 - pillSize.height / 2.0)
            : (anchorRect.maxY + 8.0 + pillSize.height / 2.0)
        let clampedCenterY = min(
            max(anchorY, 12.0 + pillSize.height / 2.0),
            max(12.0 + pillSize.height / 2.0, container.bounds.height - 12.0 - pillSize.height / 2.0)
        )

        if let c = centerXConstraint { c.isActive = false }
        if let c = yConstraint { c.isActive = false }
        let topConstant = container.bounds.height - clampedCenterY
        let cx = centerXAnchor.constraint(equalTo: container.leadingAnchor, constant: desiredCenterX)
        let cy = centerYAnchor.constraint(equalTo: container.topAnchor, constant: topConstant)
        centerXConstraint = cx
        yConstraint = cy
        cx.isActive = true
        cy.isActive = true

        isHidden = false
        NSAnimationContext.runAnimationGroup { ctx in
            ctx.duration = 0.10
            animator().alphaValue = 1.0
        }
    }

    func hide() {
        guard !isHidden else { return }
        NSAnimationContext.runAnimationGroup({ ctx in
            ctx.duration = 0.08
            animator().alphaValue = 0.0
        }, completionHandler: { [weak self] in
            guard let self, self.alphaValue <= 0.01 else { return }
            self.isHidden = true
        })
    }
}

/// 临时状态浮条（仅在缓冲/测速/换线/下一集倒计时/报错时浮现于底部控制条上方）。
final class HUDStatusPillView: NSView {
    private let labelField = PassThroughTextField(labelWithString: "")

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        wantsLayer = true
        layer?.backgroundColor = NSColor(srgbRed: 14.0 / 255.0, green: 15.0 / 255.0, blue: 19.0 / 255.0, alpha: 0.78).cgColor
        layer?.cornerRadius = 9.0
        layer?.cornerCurve = .continuous
        layer?.borderWidth = 1.0
        layer?.borderColor = NSColor.white.withAlphaComponent(0.12).cgColor
        translatesAutoresizingMaskIntoConstraints = false
        isHidden = true

        labelField.font = NSFont.systemFont(ofSize: 12.0, weight: .medium)
        labelField.textColor = ATPTheme.text.withAlphaComponent(0.92)
        labelField.alignment = .center
        labelField.lineBreakMode = .byTruncatingTail
        labelField.maximumNumberOfLines = 1
        labelField.drawsBackground = false
        labelField.isBezeled = false
        labelField.isEditable = false
        labelField.isSelectable = false
        labelField.translatesAutoresizingMaskIntoConstraints = false
        addSubview(labelField)

        NSLayoutConstraint.activate([
            labelField.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12.0),
            labelField.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12.0),
            labelField.topAnchor.constraint(equalTo: topAnchor, constant: 5.0),
            labelField.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -5.0),
            widthAnchor.constraint(lessThanOrEqualToConstant: 460.0),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    var text: String? {
        didSet {
            let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            labelField.stringValue = trimmed
            isHidden = trimmed.isEmpty
        }
    }

    var hasText: Bool {
        !labelField.stringValue.isEmpty
    }
}

/// 现代影院原生按钮：支持无框图标按钮、轻量状态胶囊（含 6pt 琥珀圆点）、细边次级按钮与哑光纯白主按钮。
final class LiquidGlassButton: NSButton {
    enum Variant {
        case borderless
        case accentIcon
        case chip
        case glass
        case primary
    }

    var variant: Variant {
        didSet { updateAppearance() }
    }
    var isCircular: Bool
    var radius: CGFloat
    var isActiveHighlight: Bool = false {
        didSet { updateAppearance() }
    }
    var horizontalPadding: CGFloat = 12.0 {
        didSet {
            updatePaddingConstraints()
            invalidateIntrinsicContentSize()
        }
    }
    var fixedHeight: CGFloat = 30.0 {
        didSet { invalidateIntrinsicContentSize() }
    }
    var symbolName: String? {
        didSet {
            updateSymbols()
            invalidateIntrinsicContentSize()
        }
    }
    var symbolPointSize: CGFloat {
        didSet {
            updateSymbols()
            invalidateIntrinsicContentSize()
        }
    }
    var symbolWeight: NSFont.Weight {
        didSet { updateSymbols() }
    }
    var trailingSymbolName: String? {
        didSet {
            updateSymbols()
            invalidateIntrinsicContentSize()
        }
    }
    var showsStatusDot: Bool {
        didSet {
            updateDotVisibility()
            invalidateIntrinsicContentSize()
        }
    }
    var hideDotWhenInactive: Bool {
        didSet {
            updateDotVisibility()
            invalidateIntrinsicContentSize()
        }
    }
    var onClick: (() -> Void)?
    var hoverLabel: String?
    var onHoverChanged: ((LiquidGlassButton, Bool) -> Void)?

    private var displayTitle: String
    private var hovered = false
    private var pressed = false
    private var tracking: NSTrackingArea?

    private let contentStack = PassThroughStackView()
    private let dotView = PassThroughView()
    private let leadingIconView = PassThroughImageView()
    private let labelField = PassThroughTextField(labelWithString: "")
    private let trailingIconView = PassThroughImageView()
    private var stackLeading: NSLayoutConstraint!
    private var stackTrailing: NSLayoutConstraint!
    private var isCenteredIconOnly: Bool {
        displayTitle.isEmpty && symbolName != nil && trailingSymbolName == nil && !showsStatusDot
    }

    init(
        title: String,
        variant: Variant = .glass,
        radius: CGFloat = 10.0,
        circular: Bool = false,
        fontSize: CGFloat = 12.5,
        weight: NSFont.Weight = .medium,
        symbolName: String? = nil,
        symbolPointSize: CGFloat = 13.0,
        symbolWeight: NSFont.Weight = .medium,
        trailingSymbolName: String? = nil,
        showsStatusDot: Bool = false,
        hideDotWhenInactive: Bool = false
    ) {
        self.displayTitle = title
        self.variant = variant
        self.radius = radius
        self.isCircular = circular
        self.symbolName = symbolName
        self.symbolPointSize = symbolPointSize
        self.symbolWeight = symbolWeight
        self.trailingSymbolName = trailingSymbolName
        self.showsStatusDot = showsStatusDot
        self.hideDotWhenInactive = hideDotWhenInactive
        super.init(frame: .zero)

        super.title = ""
        self.image = nil
        self.imagePosition = .noImage
        self.isBordered = false
        self.bezelStyle = .regularSquare
        self.focusRingType = .none
        self.wantsLayer = true
        self.target = self
        self.action = #selector(handlePress)
        layer?.masksToBounds = true

        dotView.wantsLayer = true
        dotView.layer?.cornerRadius = 3.0
        dotView.layer?.cornerCurve = .circular
        dotView.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            dotView.widthAnchor.constraint(equalToConstant: 6.0),
            dotView.heightAnchor.constraint(equalToConstant: 6.0),
        ])

        leadingIconView.imageScaling = .scaleProportionallyDown
        leadingIconView.translatesAutoresizingMaskIntoConstraints = false
        trailingIconView.imageScaling = .scaleProportionallyDown
        trailingIconView.translatesAutoresizingMaskIntoConstraints = false

        labelField.stringValue = title
        labelField.font = NSFont.systemFont(ofSize: fontSize, weight: weight)
        labelField.alignment = .center
        labelField.lineBreakMode = .byTruncatingTail
        labelField.maximumNumberOfLines = 1
        labelField.drawsBackground = false
        labelField.isBezeled = false
        labelField.isEditable = false
        labelField.isSelectable = false
        labelField.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        labelField.translatesAutoresizingMaskIntoConstraints = false

        contentStack.orientation = .horizontal
        contentStack.alignment = .centerY
        contentStack.distribution = .gravityAreas
        contentStack.spacing = 5.0
        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.addArrangedSubview(dotView)
        contentStack.addArrangedSubview(leadingIconView)
        contentStack.addArrangedSubview(labelField)
        contentStack.addArrangedSubview(trailingIconView)
        contentStack.setCustomSpacing(4.0, after: labelField)
        addSubview(contentStack)

        stackLeading = contentStack.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: horizontalPadding)
        stackTrailing = contentStack.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -horizontalPadding)
        NSLayoutConstraint.activate([
            contentStack.centerXAnchor.constraint(equalTo: centerXAnchor),
            contentStack.centerYAnchor.constraint(equalTo: centerYAnchor),
            stackLeading,
            stackTrailing,
        ])

        labelField.isHidden = title.isEmpty
        if !title.isEmpty {
            setAccessibilityTitle(title)
        }
        updateSymbols()
        updateDotVisibility()
        updatePaddingConstraints()
        updateAppearance()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var isEnabled: Bool {
        didSet { updateAppearance() }
    }

    override var title: String {
        get { displayTitle }
        set {
            displayTitle = newValue
            labelField.stringValue = newValue
            labelField.isHidden = newValue.isEmpty
            setAccessibilityTitle(newValue)
            updatePaddingConstraints()
            invalidateIntrinsicContentSize()
            updateAppearance()
        }
    }

    override var font: NSFont? {
        get { labelField.font }
        set {
            if let newValue {
                labelField.font = newValue
                invalidateIntrinsicContentSize()
            }
        }
    }

    override var intrinsicContentSize: NSSize {
        if isCircular || isCenteredIconOnly {
            return NSSize(width: fixedHeight, height: fixedHeight)
        }
        var items: [CGFloat] = []
        if !dotView.isHidden { items.append(6.0) }
        if !leadingIconView.isHidden {
            let iw = leadingIconView.image?.size.width ?? symbolPointSize
            items.append(ceil(max(iw, symbolPointSize)))
        }
        if !labelField.isHidden {
            let lw = ceil(max(labelField.intrinsicContentSize.width, labelField.attributedStringValue.size().width))
            items.append(lw)
        }
        if !trailingIconView.isHidden {
            let tw = trailingIconView.image?.size.width ?? 10.0
            items.append(ceil(max(tw, 9.0)))
        }
        let contentW = items.reduce(0, +) + CGFloat(max(0, items.count - 1)) * contentStack.spacing
        return NSSize(width: ceil(contentW) + horizontalPadding * 2.0, height: fixedHeight)
    }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let tracking { removeTrackingArea(tracking) }
        let area = NSTrackingArea(
            rect: bounds,
            options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect],
            owner: self,
            userInfo: nil
        )
        addTrackingArea(area)
        tracking = area
    }

    override func mouseEntered(with event: NSEvent) {
        hovered = true
        updateAppearance()
        onHoverChanged?(self, true)
    }

    override func mouseExited(with event: NSEvent) {
        hovered = false
        pressed = false
        updateAppearance()
        onHoverChanged?(self, false)
    }

    override func mouseDown(with event: NSEvent) {
        guard isEnabled else { return }
        onHoverChanged?(self, false)
        pressed = true
        updateAppearance()
        super.mouseDown(with: event)
        pressed = false
        updateAppearance()
    }

    override func layout() {
        super.layout()
        let effectiveRadius = isCircular
            ? (min(bounds.width, bounds.height) / 2.0)
            : min(radius, min(bounds.width, bounds.height) / 2.0)
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer?.cornerRadius = effectiveRadius
        layer?.cornerCurve = isCircular ? .circular : .continuous
        CATransaction.commit()
    }

    @objc private func handlePress() {
        onClick?()
    }

    private func updatePaddingConstraints() {
        let pad: CGFloat = (isCircular || isCenteredIconOnly) ? 0 : horizontalPadding
        stackLeading?.constant = pad
        stackTrailing?.constant = -pad
    }

    private func updateSymbols() {
        if let name = symbolName, let base = NSImage(systemSymbolName: name, accessibilityDescription: displayTitle.isEmpty ? nil : displayTitle) {
            let cfg = NSImage.SymbolConfiguration(pointSize: symbolPointSize, weight: symbolWeight)
            leadingIconView.image = base.withSymbolConfiguration(cfg) ?? base
            leadingIconView.isHidden = false
        } else {
            leadingIconView.image = nil
            leadingIconView.isHidden = true
        }

        if let tName = trailingSymbolName, let base = NSImage(systemSymbolName: tName, accessibilityDescription: nil) {
            let cfg = NSImage.SymbolConfiguration(pointSize: 9.5, weight: .semibold)
            trailingIconView.image = base.withSymbolConfiguration(cfg) ?? base
            trailingIconView.isHidden = false
        } else {
            trailingIconView.image = nil
            trailingIconView.isHidden = true
        }
        updatePaddingConstraints()
    }

    private func updateDotVisibility() {
        if !showsStatusDot {
            dotView.isHidden = true
        } else if hideDotWhenInactive && !isActiveHighlight {
            dotView.isHidden = true
        } else {
            dotView.isHidden = false
        }
    }

    private func updateAppearance() {
        updateDotVisibility()

        let bg: NSColor
        let border: NSColor
        let borderW: CGFloat
        let fg: NSColor
        let trailingFg: NSColor
        let dotColor: NSColor

        if !isEnabled {
            switch variant {
            case .borderless, .accentIcon:
                bg = .clear
                border = .clear
                borderW = 0
                fg = NSColor.white.withAlphaComponent(0.30)
            case .primary:
                bg = ATPTheme.accent.withAlphaComponent(0.28)
                border = .clear
                borderW = 0
                fg = NSColor.white.withAlphaComponent(0.42)
            case .chip, .glass:
                bg = NSColor.white.withAlphaComponent(0.03)
                border = NSColor.white.withAlphaComponent(0.05)
                borderW = 1.0
                fg = NSColor.white.withAlphaComponent(0.32)
            }
            trailingFg = fg
            dotColor = NSColor.white.withAlphaComponent(0.20)
        } else if variant == .accentIcon {
            if pressed {
                bg = ATPTheme.accent.withAlphaComponent(0.24)
                fg = ATPTheme.accentPressed
            } else if hovered {
                bg = ATPTheme.accent.withAlphaComponent(0.16)
                fg = ATPTheme.accentHover
            } else {
                bg = .clear
                fg = ATPTheme.accent
            }
            border = .clear
            borderW = 0
            trailingFg = fg
            dotColor = ATPTheme.accent
        } else if variant == .primary {
            if pressed {
                bg = ATPTheme.accentPressed
            } else if hovered {
                bg = ATPTheme.accentHover
            } else {
                bg = ATPTheme.accent
            }
            border = .clear
            borderW = 0
            fg = ATPTheme.accentInk
            trailingFg = fg
            dotColor = ATPTheme.accentInk
        } else if variant == .borderless {
            if pressed {
                bg = NSColor.white.withAlphaComponent(0.18)
            } else if hovered {
                bg = NSColor.white.withAlphaComponent(0.12)
            } else {
                bg = .clear
            }
            border = .clear
            borderW = 0
            if isActiveHighlight && !showsStatusDot {
                fg = hovered ? ATPTheme.accentHover : ATPTheme.accent
            } else {
                fg = hovered ? .white : NSColor.white.withAlphaComponent(0.90)
            }
            trailingFg = fg.withAlphaComponent(0.68)
            dotColor = isActiveHighlight ? ATPTheme.accent : NSColor.white.withAlphaComponent(0.28)
        } else if variant == .chip {
            if isActiveHighlight {
                if pressed {
                    bg = ATPTheme.accent.withAlphaComponent(0.28)
                    border = ATPTheme.accent.withAlphaComponent(0.52)
                    fg = ATPTheme.accentHover
                } else if hovered {
                    bg = ATPTheme.accent.withAlphaComponent(0.21)
                    border = ATPTheme.accent.withAlphaComponent(0.46)
                    fg = ATPTheme.accentHover
                } else {
                    bg = ATPTheme.accent.withAlphaComponent(0.14)
                    border = ATPTheme.accent.withAlphaComponent(0.34)
                    fg = ATPTheme.accent
                }
                dotColor = ATPTheme.accent
            } else {
                if pressed {
                    bg = NSColor.white.withAlphaComponent(0.18)
                    border = NSColor.white.withAlphaComponent(0.22)
                } else if hovered {
                    bg = NSColor.white.withAlphaComponent(0.13)
                    border = NSColor.white.withAlphaComponent(0.15)
                } else {
                    bg = NSColor.white.withAlphaComponent(0.065)
                    border = NSColor.white.withAlphaComponent(0.08)
                }
                fg = hovered ? .white : NSColor.white.withAlphaComponent(0.86)
                dotColor = NSColor.white.withAlphaComponent(0.28)
            }
            borderW = 1.0
            trailingFg = fg.withAlphaComponent(0.65)
        } else { // .glass（次级细边按钮，如下载面板）
            if pressed {
                bg = NSColor.white.withAlphaComponent(0.20)
                border = NSColor.white.withAlphaComponent(0.24)
            } else if hovered {
                bg = NSColor.white.withAlphaComponent(0.14)
                border = NSColor.white.withAlphaComponent(0.18)
            } else {
                bg = NSColor.white.withAlphaComponent(0.08)
                border = NSColor.white.withAlphaComponent(0.10)
            }
            borderW = 1.0
            fg = hovered ? .white : NSColor.white.withAlphaComponent(0.92)
            trailingFg = fg.withAlphaComponent(0.68)
            dotColor = isActiveHighlight ? ATPTheme.accent : NSColor.white.withAlphaComponent(0.28)
        }

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer?.backgroundColor = bg.cgColor
        layer?.borderWidth = borderW
        layer?.borderColor = border.cgColor
        dotView.layer?.backgroundColor = dotColor.cgColor
        CATransaction.commit()

        labelField.textColor = fg
        leadingIconView.contentTintColor = fg
        trailingIconView.contentTintColor = trailingFg
    }
}

/// 现代无框滑块（轨道与圆点保持真圆弧；悬停/拖拽时轨道微增粗，纯白圆点带柔阴影无黑棕描边）。
final class AmberSlider: NSView {
    var minValue: Double = 0
    var maxValue: Double = 10_000
    var value: Double = 0 {
        didSet {
            let clamped = max(minValue, min(maxValue, value))
            if clamped != value { value = clamped }
            needsDisplay = true
        }
    }
    var isEnabled: Bool = true {
        didSet { needsDisplay = true }
    }
    private(set) var isDragging: Bool = false

    let knobDiameter: CGFloat
    let knobColor: NSColor
    let fillColor: NSColor
    let continuousUpdates: Bool

    var onDragBegan: (() -> Void)?
    var onValueChanged: ((Double) -> Void)?
    var onCommit: ((Double) -> Void)?

    private var hovered = false
    private var tracking: NSTrackingArea?

    init(
        knobDiameter: CGFloat = 12.0,
        knobColor: NSColor = .white,
        fillColor: NSColor = ATPTheme.accent,
        continuousUpdates: Bool = false
    ) {
        self.knobDiameter = knobDiameter
        self.knobColor = knobColor
        self.fillColor = fillColor
        self.continuousUpdates = continuousUpdates
        super.init(frame: .zero)
        wantsLayer = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var intrinsicContentSize: NSSize {
        NSSize(width: NSView.noIntrinsicMetric, height: max(20, knobDiameter + 8))
    }

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        if let tracking { removeTrackingArea(tracking) }
        let area = NSTrackingArea(rect: bounds, options: [.mouseEnteredAndExited, .activeInKeyWindow, .inVisibleRect], owner: self, userInfo: nil)
        addTrackingArea(area)
        tracking = area
    }

    override func mouseEntered(with event: NSEvent) {
        hovered = true
        needsDisplay = true
    }

    override func mouseExited(with event: NSEvent) {
        hovered = false
        needsDisplay = true
    }

    private func valueFor(point: NSPoint) -> Double {
        let pad = knobDiameter / 2.0 + 1.0
        let span = max(1.0, bounds.width - pad * 2.0)
        let frac = max(0.0, min(1.0, (point.x - pad) / span))
        return minValue + frac * (maxValue - minValue)
    }

    override func mouseDown(with event: NSEvent) {
        guard isEnabled else { return }
        isDragging = true
        onDragBegan?()
        let pt = convert(event.locationInWindow, from: nil)
        value = valueFor(point: pt)
        onValueChanged?(value)
        if continuousUpdates { onCommit?(value) }
    }

    override func mouseDragged(with event: NSEvent) {
        guard isEnabled, isDragging else { return }
        let pt = convert(event.locationInWindow, from: nil)
        value = valueFor(point: pt)
        onValueChanged?(value)
        if continuousUpdates { onCommit?(value) }
    }

    override func mouseUp(with event: NSEvent) {
        guard isDragging else { return }
        let pt = convert(event.locationInWindow, from: nil)
        if isEnabled {
            value = valueFor(point: pt)
            onValueChanged?(value)
        }
        isDragging = false
        onCommit?(value)
    }

    override func draw(_ dirtyRect: NSRect) {
        let active = (hovered || isDragging) && isEnabled
        let pad = knobDiameter / 2.0 + 1.0
        let trackH: CGFloat = active ? 4.5 : 3.0
        let trackW = max(1.0, bounds.width - pad * 2.0)
        let midY = bounds.midY
        let trackRect = NSRect(x: pad, y: midY - trackH / 2.0, width: trackW, height: trackH)
        let trackPath = NSBezierPath(roundedRect: trackRect, xRadius: trackH / 2.0, yRadius: trackH / 2.0)
        NSColor.white.withAlphaComponent(0.18).setFill()
        trackPath.fill()

        let range = max(0.0001, maxValue - minValue)
        let frac = CGFloat(max(0.0, min(1.0, (value - minValue) / range)))
        let fillW = trackW * frac
        if fillW > 0.5 {
            let fillRect = NSRect(x: pad, y: midY - trackH / 2.0, width: fillW, height: trackH)
            let fillPath = NSBezierPath(roundedRect: fillRect, xRadius: trackH / 2.0, yRadius: trackH / 2.0)
            (isEnabled ? fillColor : ATPTheme.textDim).setFill()
            fillPath.fill()
        }

        let kSize = active ? knobDiameter + 2.0 : knobDiameter
        let knobCenterX = pad + fillW
        let knobRect = NSRect(x: knobCenterX - kSize / 2.0, y: midY - kSize / 2.0, width: kSize, height: kSize)
        let knobPath = NSBezierPath(ovalIn: knobRect)
        let fillCol = isEnabled ? knobColor : NSColor(srgbRed: 96.0 / 255.0, green: 100.0 / 255.0, blue: 112.0 / 255.0, alpha: 1.0)

        NSGraphicsContext.saveGraphicsState()
        let shadow = NSShadow()
        shadow.shadowColor = NSColor.black.withAlphaComponent(0.45)
        shadow.shadowOffset = NSSize(width: 0, height: -1)
        shadow.shadowBlurRadius = 4.0
        shadow.set()
        fillCol.setFill()
        knobPath.fill()
        NSGraphicsContext.restoreGraphicsState()
    }
}

/// 顶部空白标题区（支持窗口模式按住拖动、双击缩放）。
final class DraggableTitleLabel: NSTextField {
    var onDragWindow: ((NSEvent) -> Void)?
    var onZoomWindow: (() -> Void)?

    override func mouseDown(with event: NSEvent) {
        if event.clickCount == 2 {
            onZoomWindow?()
        } else if event.clickCount == 1 {
            onDragWindow?(event)
        }
    }
}

// MARK: - 极简标题浮片与居中紧凑悬浮控制条（对标 IINA）

final class PlayerTopHUDView: NSView {
    let panel = LiquidGlassPanelView(cornerRadius: 12.0, tintAlpha: 0.72)

    let backButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 7.0,
        symbolName: "chevron.left", symbolPointSize: 12.5, symbolWeight: .semibold
    )
    let titleLabel = DraggableTitleLabel(labelWithString: "")

    var onDragWindow: ((NSEvent) -> Void)? {
        didSet { titleLabel.onDragWindow = onDragWindow }
    }
    var onZoomWindow: (() -> Void)? {
        didSet { titleLabel.onZoomWindow = onZoomWindow }
    }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        translatesAutoresizingMaskIntoConstraints = false
        panel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(panel)

        NSLayoutConstraint.activate([
            panel.leadingAnchor.constraint(equalTo: leadingAnchor),
            panel.trailingAnchor.constraint(equalTo: trailingAnchor),
            panel.topAnchor.constraint(equalTo: topAnchor),
            panel.bottomAnchor.constraint(equalTo: bottomAnchor),
            panel.heightAnchor.constraint(equalToConstant: 34),
            panel.widthAnchor.constraint(lessThanOrEqualToConstant: 380),
        ])

        backButton.fixedHeight = 26
        backButton.widthAnchor.constraint(equalToConstant: 26).isActive = true
        backButton.hoverLabel = "返回片库 (Esc)"
        backButton.setAccessibilityLabel("返回片库")
        backButton.setContentHuggingPriority(.required, for: .horizontal)
        backButton.setContentCompressionResistancePriority(.required, for: .horizontal)

        titleLabel.font = NSFont.systemFont(ofSize: 13.0, weight: .semibold)
        titleLabel.textColor = ATPTheme.text
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        titleLabel.setContentHuggingPriority(.defaultHigh, for: .horizontal)

        let row = NSStackView(views: [backButton, titleLabel])
        row.orientation = .horizontal
        row.alignment = .centerY
        row.spacing = 4
        row.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(row)
        NSLayoutConstraint.activate([
            row.leadingAnchor.constraint(equalTo: panel.leadingAnchor, constant: 6),
            row.trailingAnchor.constraint(equalTo: panel.trailingAnchor, constant: -12),
            row.centerYAnchor.constraint(equalTo: panel.centerYAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }
}

final class PlayerBottomHUDView: NSView {
    let panel = LiquidGlassPanelView(cornerRadius: 16.0, tintAlpha: 0.72)

    // 第一行左侧：音量
    let muteButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 7.0,
        symbolName: "speaker.wave.2.fill", symbolPointSize: 13.0, symbolWeight: .medium
    )
    let volumeSlider = AmberSlider(
        knobDiameter: 9.5, knobColor: .white,
        fillColor: NSColor.white.withAlphaComponent(0.90), continuousUpdates: true
    )

    // 第一行正中：传输控制（无框主题橙主图标）
    let prevButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "backward.end.fill", symbolPointSize: 13.0, symbolWeight: .medium
    )
    let pauseButton = LiquidGlassButton(
        title: "", variant: .accentIcon, radius: 10.0,
        symbolName: "pause.fill", symbolPointSize: 18.0, symbolWeight: .bold
    )
    let nextButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "forward.end.fill", symbolPointSize: 13.0, symbolWeight: .medium
    )

    // 第一行右侧：纯 SF Symbol 小图标（Hover 显示悬浮文字）
    let lineButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "antenna.radiowaves.left.and.right", symbolPointSize: 13.0, symbolWeight: .medium
    )
    let skipAdsButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "shield.lefthalf.filled", symbolPointSize: 13.0, symbolWeight: .medium
    )
    let settingsButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "gearshape", symbolPointSize: 13.5, symbolWeight: .medium
    )
    let downloadButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "arrow.down.circle", symbolPointSize: 13.0, symbolWeight: .medium
    )
    let fullscreenButton = LiquidGlassButton(
        title: "", variant: .borderless, radius: 8.0,
        symbolName: "arrow.up.left.and.arrow.down.right", symbolPointSize: 12.5, symbolWeight: .medium
    )

    // 第二行：左已播 — 中进度条 — 右总时长
    let elapsedLabel = NSTextField(labelWithString: "00:00")
    let seekSlider = AmberSlider(knobDiameter: 10.0, knobColor: .white, fillColor: ATPTheme.accent, continuousUpdates: false)
    let durationLabel = NSTextField(labelWithString: "--:--")

    var allHoverButtons: [LiquidGlassButton] {
        [muteButton, prevButton, pauseButton, nextButton, lineButton, skipAdsButton, settingsButton, downloadButton, fullscreenButton]
    }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        translatesAutoresizingMaskIntoConstraints = false
        panel.translatesAutoresizingMaskIntoConstraints = false
        addSubview(panel)
        NSLayoutConstraint.activate([
            panel.leadingAnchor.constraint(equalTo: leadingAnchor),
            panel.trailingAnchor.constraint(equalTo: trailingAnchor),
            panel.topAnchor.constraint(equalTo: topAnchor),
            panel.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])

        // 左侧音量组
        muteButton.fixedHeight = 26
        muteButton.widthAnchor.constraint(equalToConstant: 26).isActive = true
        muteButton.setAccessibilityLabel("静音")
        muteButton.hoverLabel = "静音 (M)"

        volumeSlider.minValue = 0
        volumeSlider.maxValue = 100
        volumeSlider.value = 50
        volumeSlider.widthAnchor.constraint(equalToConstant: 68).isActive = true

        let leftGroup = NSStackView(views: [muteButton, volumeSlider])
        leftGroup.orientation = .horizontal
        leftGroup.alignment = .centerY
        leftGroup.spacing = 4
        leftGroup.translatesAutoresizingMaskIntoConstraints = false

        // 中央传输组（严格居中）
        prevButton.fixedHeight = 28
        prevButton.widthAnchor.constraint(equalToConstant: 28).isActive = true
        prevButton.hoverLabel = "上一集 (⌃←)"
        prevButton.setAccessibilityLabel("上一集")

        pauseButton.fixedHeight = 34
        pauseButton.widthAnchor.constraint(equalToConstant: 34).isActive = true
        pauseButton.isEnabled = false
        pauseButton.hoverLabel = "暂停 (空格)"
        pauseButton.setAccessibilityLabel("暂停")

        nextButton.fixedHeight = 28
        nextButton.widthAnchor.constraint(equalToConstant: 28).isActive = true
        nextButton.hoverLabel = "下一集 (⌃→)"
        nextButton.setAccessibilityLabel("下一集")

        let centerGroup = NSStackView(views: [prevButton, pauseButton, nextButton])
        centerGroup.orientation = .horizontal
        centerGroup.alignment = .centerY
        centerGroup.spacing = 10
        centerGroup.translatesAutoresizingMaskIntoConstraints = false

        // 右侧工具图标组
        for btn in [lineButton, skipAdsButton, settingsButton, downloadButton, fullscreenButton] {
            btn.fixedHeight = 28
            btn.widthAnchor.constraint(equalToConstant: 28).isActive = true
            btn.setContentHuggingPriority(.required, for: .horizontal)
            btn.setContentCompressionResistancePriority(.required, for: .horizontal)
        }
        lineButton.isHidden = true
        lineButton.hoverLabel = "线路"
        lineButton.setAccessibilityLabel("线路与自动选线")

        skipAdsButton.hoverLabel = "去广告"
        skipAdsButton.setAccessibilityLabel("去广告与跑马灯屏蔽")

        settingsButton.hoverLabel = "播放设置"
        settingsButton.setAccessibilityLabel("播放设置")

        downloadButton.isHidden = true
        downloadButton.hoverLabel = "下载当前视频"
        downloadButton.setAccessibilityLabel("下载")

        fullscreenButton.hoverLabel = "全屏 (⌃⌘F / F11)"
        fullscreenButton.setAccessibilityLabel("全屏")

        let rightGroup = NSStackView(views: [lineButton, skipAdsButton, settingsButton, downloadButton, fullscreenButton])
        rightGroup.orientation = .horizontal
        rightGroup.alignment = .centerY
        rightGroup.spacing = 3
        rightGroup.translatesAutoresizingMaskIntoConstraints = false

        let controlsRow = NSView()
        controlsRow.translatesAutoresizingMaskIntoConstraints = false
        controlsRow.addSubview(leftGroup)
        controlsRow.addSubview(centerGroup)
        controlsRow.addSubview(rightGroup)
        NSLayoutConstraint.activate([
            controlsRow.heightAnchor.constraint(equalToConstant: 34),

            leftGroup.leadingAnchor.constraint(equalTo: controlsRow.leadingAnchor),
            leftGroup.centerYAnchor.constraint(equalTo: controlsRow.centerYAnchor),

            centerGroup.centerXAnchor.constraint(equalTo: controlsRow.centerXAnchor),
            centerGroup.centerYAnchor.constraint(equalTo: controlsRow.centerYAnchor),

            rightGroup.trailingAnchor.constraint(equalTo: controlsRow.trailingAnchor),
            rightGroup.centerYAnchor.constraint(equalTo: controlsRow.centerYAnchor),

            leftGroup.trailingAnchor.constraint(lessThanOrEqualTo: centerGroup.leadingAnchor, constant: -12),
            rightGroup.leadingAnchor.constraint(greaterThanOrEqualTo: centerGroup.trailingAnchor, constant: 12),
        ])

        // 第二行进度条
        elapsedLabel.font = NSFont.monospacedDigitSystemFont(ofSize: 11.0, weight: .medium)
        elapsedLabel.textColor = NSColor.white.withAlphaComponent(0.74)
        elapsedLabel.alignment = .right
        elapsedLabel.widthAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        elapsedLabel.setContentHuggingPriority(.required, for: .horizontal)
        elapsedLabel.setContentCompressionResistancePriority(.required, for: .horizontal)

        seekSlider.minValue = 0
        seekSlider.maxValue = 10_000
        seekSlider.isEnabled = false
        seekSlider.setContentHuggingPriority(.defaultLow, for: .horizontal)

        durationLabel.font = NSFont.monospacedDigitSystemFont(ofSize: 11.0, weight: .medium)
        durationLabel.textColor = NSColor.white.withAlphaComponent(0.56)
        durationLabel.alignment = .left
        durationLabel.widthAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        durationLabel.setContentHuggingPriority(.required, for: .horizontal)
        durationLabel.setContentCompressionResistancePriority(.required, for: .horizontal)

        let progressRow = NSStackView(views: [elapsedLabel, seekSlider, durationLabel])
        progressRow.orientation = .horizontal
        progressRow.alignment = .centerY
        progressRow.spacing = 10
        progressRow.translatesAutoresizingMaskIntoConstraints = false
        progressRow.heightAnchor.constraint(equalToConstant: 20).isActive = true

        let stack = NSStackView(views: [controlsRow, progressRow])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 6
        stack.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: panel.leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(equalTo: panel.trailingAnchor, constant: -16),
            stack.topAnchor.constraint(equalTo: panel.topAnchor, constant: 10),
            stack.bottomAnchor.constraint(equalTo: panel.bottomAnchor, constant: -10),
            controlsRow.widthAnchor.constraint(equalTo: stack.widthAnchor),
            progressRow.widthAnchor.constraint(equalTo: stack.widthAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func setClock(elapsed: String, total: String) {
        elapsedLabel.stringValue = elapsed
        durationLabel.stringValue = total
    }

    func setPaused(_ paused: Bool) {
        pauseButton.symbolName = paused ? "play.fill" : "pause.fill"
        pauseButton.hoverLabel = paused ? "播放 (空格)" : "暂停 (空格)"
        pauseButton.setAccessibilityLabel(paused ? "播放" : "暂停")
    }

    func setVolume(_ volume: Int, muted: Bool) {
        let iconName: String
        if muted || volume == 0 {
            iconName = "speaker.slash.fill"
        } else if volume < 35 {
            iconName = "speaker.wave.1.fill"
        } else if volume < 70 {
            iconName = "speaker.wave.2.fill"
        } else {
            iconName = "speaker.wave.3.fill"
        }
        muteButton.symbolName = iconName
        muteButton.isActiveHighlight = muted
        let label = muted ? "取消静音 (M)" : "音量 \(volume)% (M)"
        muteButton.hoverLabel = label
        muteButton.setAccessibilityLabel(muted ? "已静音" : "音量 \(volume)%")
    }

    func setFullscreen(_ fullscreen: Bool) {
        fullscreenButton.symbolName = fullscreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right"
        fullscreenButton.hoverLabel = fullscreen ? "退出全屏 (⌃⌘F / F11)" : "全屏 (⌃⌘F / F11)"
        fullscreenButton.setAccessibilityLabel(fullscreen ? "退出全屏" : "全屏")
    }

    func setEpisodeNavigation(hasPrevious: Bool, hasNext: Bool) {
        let showEpisodeNav = hasPrevious || hasNext
        prevButton.isHidden = !showEpisodeNav
        nextButton.isHidden = !showEpisodeNav
        prevButton.isEnabled = hasPrevious
        nextButton.isEnabled = hasNext
    }
}
