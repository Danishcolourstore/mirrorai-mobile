import SwiftUI

/// MirrorAI for iPhone and iPad: import from a USB-C camera, review, send to the
/// live gallery. Same backend calls as the Android relay and the web app.
@main
struct MirrorAIApp: App {
    @StateObject private var model = AppModel()
    var body: some Scene {
        WindowGroup {
            RootView().environmentObject(model).preferredColorScheme(.dark)
        }
    }
}
