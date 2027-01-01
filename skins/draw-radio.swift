// Draws the Nebula images for TopWay's Radio app (com.tw.radio). Own drawings at the sizes that app expects.
// Usage: swift draw-radio.swift <out res dir> <inter_bold.ttf> <inter_semibold.ttf> [preview.png]
import AppKit
let a = CommandLine.arguments
let res = a[1]
func font(_ path: String, _ size: CGFloat) -> NSFont {
    let d = CTFontManagerCreateFontDescriptorsFromURL(URL(fileURLWithPath: path) as CFURL) as! [CTFontDescriptor]
    return CTFontCreateWithFontDescriptor(d[0], size, nil) as NSFont
}
func rgb(_ h: Int, _ al: CGFloat = 1) -> NSColor { NSColor(srgbRed: CGFloat(h >> 16 & 255) / 255, green: CGFloat(h >> 8 & 255) / 255, blue: CGFloat(h & 255) / 255, alpha: al) }
let BG = rgb(0x101114), CARD = rgb(0x1C1D21), PRESS = rgb(0x34373F), SEL = rgb(0x3A3E48), FG = rgb(0xF2F4F7), MUTED = rgb(0xA9ACB5), OK = rgb(0xA6E8BD)
var images: [String: NSBitmapImageRep] = [:]
// Top-left origin, like Android.
func image(_ w: Int, _ h: Int, _ draw: () -> Void) -> NSBitmapImageRep {
    let r = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: w, pixelsHigh: h, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    let c = NSGraphicsContext(bitmapImageRep: r)!
    let flipped = NSGraphicsContext(cgContext: c.cgContext, flipped: true)
    c.cgContext.translateBy(x: 0, y: CGFloat(h)); c.cgContext.scaleBy(x: 1, y: -1)
    NSGraphicsContext.current = flipped
    draw()
    NSGraphicsContext.restoreGraphicsState()
    return r
}
func save(_ r: NSBitmapImageRep, _ path: String) { try! r.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: path)) }
func put(_ name: String, _ r: NSBitmapImageRep) {
    images[name] = r
    // The app carries each image in two folders; a skin must answer for the same two (the unit picks sw450dp).
    for dir in ["drawable-mdpi-v4", "drawable-sw450dp-mdpi-v13"] { save(r, "\(res)/\(dir)/\(name).png") }
}
func round(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat, _ c: NSColor) { c.setFill(); NSBezierPath(roundedRect: NSRect(x: x, y: y, width: w, height: h), xRadius: r, yRadius: r).fill() }
func words(_ s: String, _ f: NSFont, _ c: NSColor, cx: CGFloat, top: CGFloat) {
    let t = NSAttributedString(string: s, attributes: [.font: f, .foregroundColor: c]); t.draw(at: NSPoint(x: cx - t.size().width / 2, y: top))
}
func line(_ p: [(CGFloat, CGFloat)], _ w: CGFloat, _ c: NSColor, close: Bool = false) {
    let b = NSBezierPath(); b.lineWidth = w; b.lineCapStyle = .round; b.lineJoinStyle = .round
    b.move(to: NSPoint(x: p[0].0, y: p[0].1)); p.dropFirst().forEach { b.line(to: NSPoint(x: $0.0, y: $0.1)) }
    if close { b.close() }; c.setStroke(); b.stroke()
}
let bold = a[2], semi = a[3]
for d in 0...9 { put("tr_digit\(d)", image(63, 120) { words("\(d)", font(bold, 100), FG, cx: 31.5, top: -1) }) }
put("tr_point", image(22, 120) { NSBezierPath(ovalIn: NSRect(x: 3, y: 79, width: 16, height: 16)).addClip(); FG.setFill(); NSRect(x: 0, y: 0, width: 22, height: 120).fill() })
put("tr_bar", image(25, 56) { round(9.5, 2, 6, 52, 3, FG) })
for (side, flip) in [("left", false), ("right", true)] { for (state, c) in [("normal", MUTED), ("pressed", FG)] {
    put("tr_step_\(side)_\(state)", image(58, 93) { line(flip ? [(21, 27), (39, 46.5), (21, 66)] : [(37, 27), (19, 46.5), (37, 66)], 6, c) })
} }
put("tr_b_0", image(32, 32) { let b = NSBezierPath(ovalIn: NSRect(x: 8, y: 8, width: 16, height: 16)); b.lineWidth = 2.5; MUTED.setStroke(); b.stroke() })
put("tr_b_1", image(32, 32) { OK.setFill(); NSBezierPath(ovalIn: NSRect(x: 7, y: 7, width: 18, height: 18)).fill() })
// The scales, drawn at the width the unit shows them; each figure at its place on TopWay's own scale (80, 200, ... of 765).
let scales: [(String, [String], CGFloat, Int)] = [("fm", ["85", "90", "95", "100", "105", "110"], 121, 10), ("am", ["520", "760", "1000", "1240", "1480", "1720"], 120, 6),
    ("ee", ["65", "67", "69", "71", "73", "75"], 120, 8), ("jp", ["76", "80", "84", "88", "92", "96"], 120, 8), ("sa", ["75", "81.6", "88.2", "94.8", "101.4", "108"], 120, 6)]
for (name, labels, step, parts) in scales {
    put("tr_bg_\(name)", image(1264, 69) {
        round(0, 0, 1264, 69, 22, CARD)
        let k: CGFloat = 1264 / 765
        for i in -parts...(labels.count * parts) {
            let x = (80 + step * CGFloat(i) / CGFloat(parts)) * k
            if x < 16 || x > 1248 { continue }
            let big = i % parts == 0 && i >= 0 && i / parts < labels.count
            round(x - 1, 12, 2, big ? 24 : 12, 1, big ? FG : rgb(0xA9ACB5, 0.5))
            if big { words(labels[i / parts], font(semi, 18), MUTED, cx: x, top: 40) }
        }
    })
}
put("tr_bg_rds", image(765, 34) { round(0, 0, 765, 34, 12, CARD) })
put("b_home", image(44, 30) { line([(12.5, 14), (22, 5.5), (31.5, 14)], 2.6, FG); line([(15, 13), (15, 25), (29, 25), (29, 13)], 2.6, FG) })
put("b_back", image(44, 30) { line([(20, 5), (13, 11.5), (20, 18)], 2.6, FG); line([(13.5, 11.5), (26, 11.5), (31, 15), (31, 20), (26, 24.5), (18, 24.5)], 2.6, FG) })
func skip(_ right: Bool) {
    func x(_ v: CGFloat) -> CGFloat { right ? v : 44 - v }
    let t = NSBezierPath(); t.move(to: NSPoint(x: x(14), y: 5)); t.line(to: NSPoint(x: x(28), y: 15)); t.line(to: NSPoint(x: x(14), y: 25)); t.close()
    t.lineJoinStyle = .round; t.lineWidth = 2; FG.setFill(); FG.setStroke(); t.fill(); t.stroke(); line([(x(31), 6), (x(31), 24)], 3.4, FG)
}
put("b_next", image(44, 30) { skip(true) }); put("b_prev", image(44, 30) { skip(false) })

// What the Radio app should look like with them, placed as its layout for this screen does.
if a.count > 4 {
    func draw(_ n: String, _ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) {
        images[n]!.draw(in: NSRect(x: x, y: y, width: w, height: h), from: .zero, operation: .sourceOver, fraction: 1, respectFlipped: true, hints: nil)
    }
    save(image(1280, 480) {
        BG.setFill(); NSRect(x: 0, y: 0, width: 1280, height: 480).fill()
        draw("tr_bg_fm", 8, 0, 1264, 70); draw("tr_bar", 660, 4, 25, 56)
        var x: CGFloat = 640 - (63 * 3 + 22 + 16) / 2
        for d in ["tr_digit9", "tr_digit8", "tr_point", "tr_digit3"] { let w = CGFloat(images[d]!.pixelsWide); draw(d, x, 109, w, 120); x += w + 4 }
        draw("tr_step_left_normal", 400, 122, 58, 93); draw("tr_step_right_normal", 822, 122, 58, 93)
        words("FM1", font(semi, 30), FG, cx: 42, top: 84); words("MHz", font(semi, 20), MUTED, cx: 1236, top: 156)
        let stations = ["91.10", "93.50", "98.30", "92.70", "94.30", "104.00"]
        for (i, s) in stations.enumerated() {
            let px = 8 + 1264 / 3 * CGFloat(i % 3) + 7, py: CGFloat = 268 + 8 + CGFloat(i / 3) * 60
            round(px, py, 1264 / 3 - 14, 56, 20, i == 2 ? SEL : CARD)
            if i == 2 { let b = NSBezierPath(roundedRect: NSRect(x: px + 1, y: py + 1, width: 1264 / 3 - 16, height: 54), xRadius: 19, yRadius: 19); b.lineWidth = 2; FG.setStroke(); b.stroke() }
            words(s, font(semi, 26), .white, cx: px + 203, top: py + 12)
        }
        round(8, 405, 72, 65, 24, CARD); draw("b_home", 22, 422, 44, 30); round(1200, 405, 72, 65, 24, CARD); draw("b_back", 1214, 422, 44, 30)
        for (i, s) in ["FM", "", "Scan", "", "AM", "Search"].enumerated() {
            let w: CGFloat = 1108 / 6, px = 86 + w * CGFloat(i)
            round(px + 4, 405, w - 8, 65, 24, CARD)
            if s.isEmpty { draw(i == 1 ? "b_prev" : "b_next", px + w / 2 - 22, 422, 44, 30) } else { words(s, font(semi, 24), .white, cx: px + w / 2, top: 422) }
        }
    }, a[4])
}
