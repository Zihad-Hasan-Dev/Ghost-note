import SwiftUI
import GhostNotesKit

@main
struct iOSApp: App {
    init() {
        // Starts dependency injection, logging, lifecycle tracking and the crash hook in shared Kotlin code.
        MainViewControllerKt.doInitGhostNotesIos()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .ignoresSafeArea(.all) // Compose handles insets itself (WindowInsets.safeDrawing)
                .preferredColorScheme(.dark)
        }
    }
}
