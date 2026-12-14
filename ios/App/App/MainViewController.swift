import UIKit
import Capacitor

/// The app's web view controller: Capacitor's, plus our own plugins that live in this project.
class MainViewController: CAPBridgeViewController {
    override open func capacitorDidLoad() {
        bridge?.registerPluginInstance(NearbyPlugin())
    }
}
