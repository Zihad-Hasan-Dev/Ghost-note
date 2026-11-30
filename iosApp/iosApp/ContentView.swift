import SwiftUI
import UIKit
import GhostNotesKit

/// Hosts the shared Compose Multiplatform UI (`GhostNotesApp`) inside SwiftUI.
/// Phase 3 adds a native ARKit view (ARSCNView or RealityKit) next to this for the AR camera.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct ContentView: View {
    var body: some View {
        ComposeView()
            .background(Color(red: 13 / 255, green: 18 / 255, blue: 22 / 255))
    }
}
