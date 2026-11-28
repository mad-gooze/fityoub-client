import SwiftUI

@main
struct StillApp: App {
  var body: some Scene {
    WindowGroup {
      ScaleWebView()
        .ignoresSafeArea()
    }
  }
}
