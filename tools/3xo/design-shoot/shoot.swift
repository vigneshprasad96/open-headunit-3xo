// Renders an HTML file to PNG with WebKit at an exact viewport size.
// Usage: shoot <file.html?query> <out.png> [width] [height] [scale]
import AppKit
import WebKit

let args = CommandLine.arguments
let target = args[1], out = args[2]
let w = Double(args.count > 3 ? args[3] : "1280")!, h = Double(args.count > 4 ? args[4] : "480")!
let scale = Double(args.count > 5 ? args[5] : "1")!

class Shooter: NSObject, WKNavigationDelegate {
    let view: WKWebView
    init(_ v: WKWebView) { view = v }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            let cfg = WKSnapshotConfiguration()
            cfg.rect = CGRect(x: 0, y: 0, width: w, height: h)
            cfg.snapshotWidth = NSNumber(value: w * scale)
            webView.takeSnapshot(with: cfg) { image, error in
                guard let image = image, let tiff = image.tiffRepresentation,
                      let rep = NSBitmapImageRep(data: tiff),
                      let png = rep.representation(using: .png, properties: [:]) else {
                    print("snapshot failed: \(String(describing: error))"); exit(1)
                }
                try! png.write(to: URL(fileURLWithPath: out))
                print(out); exit(0)
            }
        }
    }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { print(error); exit(1) }
}

let app = NSApplication.shared
app.setActivationPolicy(.prohibited)
let conf = WKWebViewConfiguration()
conf.preferences.setValue(true, forKey: "allowFileAccessFromFileURLs")
let web = WKWebView(frame: NSRect(x: 0, y: 0, width: w, height: h), configuration: conf)
let shooter = Shooter(web)
web.navigationDelegate = shooter
let parts = target.split(separator: "?", maxSplits: 1).map(String.init)
var comps = URLComponents(url: URL(fileURLWithPath: parts[0]), resolvingAgainstBaseURL: false)!
if parts.count > 1 { comps.query = parts[1] }
web.loadFileURL(comps.url!, allowingReadAccessTo: URL(fileURLWithPath: parts[0]).deletingLastPathComponent())
DispatchQueue.main.asyncAfter(deadline: .now() + 30) { print("timeout"); exit(2) }
app.run()
