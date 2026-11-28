import WebKit

final class WebScheme: NSObject, WKURLSchemeHandler {
  private var stopped = Set<ObjectIdentifier>()

  func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
    let id = ObjectIdentifier(task)
    guard let url = task.request.url else {
      task.didFailWithError(URLError(.badURL))
      return
    }
    let relative = url.path == "/" ? "index.html" : String(url.path.dropFirst())
    let root = Bundle.main.resourceURL?.appendingPathComponent("web", isDirectory: true)
    let file = root?.appendingPathComponent(relative)
    guard let root, let file, file.standardizedFileURL.path.hasPrefix(root.standardizedFileURL.path),
          let data = try? Data(contentsOf: file) else {
      if stopped.contains(id) { return }
      task.didFailWithError(URLError(.fileDoesNotExist))
      return
    }
    if stopped.contains(id) { return }
    let response = HTTPURLResponse(
      url: url,
      statusCode: 200,
      httpVersion: "HTTP/1.1",
      headerFields: [
        "Content-Type": Self.mime(file.pathExtension),
        "Content-Length": "\(data.count)",
        "Cache-Control": "no-store",
      ]
    )
    task.didReceive(response!)
    task.didReceive(data)
    task.didFinish()
  }

  func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {
    stopped.insert(ObjectIdentifier(task))
  }

  private static func mime(_ ext: String) -> String {
    switch ext {
    case "html": return "text/html; charset=utf-8"
    case "js", "mjs": return "text/javascript; charset=utf-8"
    case "css": return "text/css; charset=utf-8"
    case "ttf": return "font/ttf"
    case "json": return "application/json"
    default: return "application/octet-stream"
    }
  }
}
