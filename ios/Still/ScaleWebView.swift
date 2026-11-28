import SwiftUI
import WebKit

final class WeakScriptHandler: NSObject, WKScriptMessageHandler {
  weak var model: ScaleModel?
  func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
    model?.receive(message)
  }
}

final class ScaleModel: NSObject {
  let bluetooth = ScaleBluetooth()
  let health = HealthStore()
  weak var webView: WKWebView?
  private let handler = WeakScriptHandler()

  override init() {
    super.init()
    handler.model = self
    bluetooth.onPacket = { [weak self] bytes in
      let list = bytes.map(String.init).joined(separator: ",")
      self?.js("window.stillOnPacket&&window.stillOnPacket([\(list)])")
    }
    bluetooth.onDevice = { [weak self] name in
      self?.js("window.stillOnDevice&&window.stillOnDevice(\(Self.json(["name": name])))")
    }
    bluetooth.onStatus = { [weak self] text, failed in
      self?.js("window.stillOnStatus&&window.stillOnStatus(\(Self.json(["text": text, "failed": failed])))")
    }
    bluetooth.onDisconnect = { [weak self] in
      self?.js("window.stillOnDisconnect&&window.stillOnDisconnect()")
    }
    bluetooth.prepare()
  }

  func makeWebView() -> WKWebView {
    let configuration = WKWebViewConfiguration()
    configuration.setURLSchemeHandler(WebScheme(), forURLScheme: "still")
    configuration.userContentController.add(handler, name: "still")
    let script = WKUserScript(
      source: "window.stillNative=true;window.stillProvider=\"Apple Health\";",
      injectionTime: .atDocumentStart,
      forMainFrameOnly: true
    )
    configuration.userContentController.addUserScript(script)
    let webView = WKWebView(frame: .zero, configuration: configuration)
    webView.isOpaque = false
    webView.backgroundColor = UIColor(red: 0.835, green: 0.890, blue: 0.894, alpha: 1)
    webView.scrollView.contentInsetAdjustmentBehavior = .never
    self.webView = webView
    webView.load(URLRequest(url: URL(string: "still://scale/index.html")!))
    return webView
  }

  func receive(_ message: WKScriptMessage) {
    guard let body = message.body as? [String: Any], let cmd = body["cmd"] as? String else { return }
    switch cmd {
    case "connect":
      bluetooth.connect()
    case "write":
      let numbers = body["data"] as? [NSNumber] ?? []
      bluetooth.write(numbers.map { UInt8(truncatingIfNeeded: $0.intValue) })
    case "health":
      guard let data = try? JSONSerialization.data(withJSONObject: body),
            let write = try? JSONDecoder().decode(HealthWrite.self, from: data) else { return }
      health.save(write) { [weak self] result in
        guard let encoded = try? JSONEncoder().encode(result),
              let text = String(data: encoded, encoding: .utf8) else { return }
        self?.js("window.stillHealth&&window.stillHealth(\(text))")
      }
    default:
      break
    }
  }

  private func js(_ source: String) {
    DispatchQueue.main.async { [weak self] in
      self?.webView?.evaluateJavaScript(source)
    }
  }

  private static func json(_ value: Any) -> String {
    guard let data = try? JSONSerialization.data(withJSONObject: value),
          let text = String(data: data, encoding: .utf8) else { return "null" }
    return text
  }
}

struct ScaleWebView: UIViewRepresentable {
  func makeCoordinator() -> ScaleModel { ScaleModel() }

  func makeUIView(context: Context) -> WKWebView {
    context.coordinator.makeWebView()
  }

  func updateUIView(_ uiView: WKWebView, context: Context) {}
}
