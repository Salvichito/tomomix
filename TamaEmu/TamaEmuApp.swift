import SwiftUI

@main
struct TamaEmuApp: App {
    @State private var purchases = PurchaseManager()

    init() {
        AppSettings.migrateAmbientToTheme()
        AppSettings.migrateVolumeCurve()
        WidgetSharedState.migrateScreenGlare()
        GlobalClock.migrate()
        NotificationScheduler.configure()
        BackgroundRefresh.observeAppState()
        WatchRemote.shared.start()
        // A/B/C on the home-screen widget (see PressWidgetButtonIntent).
        PressWidgetButtonIntent.handler = { id, button in
            await GalleryViewModel.shared.pressFromWidget(id, button: button)
        }
        GamepadInput.shared.start()
        // The gallery's page dots run with backgroundDisplayMode(.never), so there's
        // no system scrim behind them — the default translucent-gray dot tint reads
        // fine on dark content but nearly disappears on a light background. .label
        // is a dynamic color, so this still adapts correctly per-page even though
        // TamaGalleryView can force light/dark via .preferredColorScheme.
        UIPageControl.appearance().pageIndicatorTintColor = .pageDotOther
        UIPageControl.appearance().currentPageIndicatorTintColor = .pageDotCurrent
    }

    var body: some Scene {
        WindowGroup {
            TamaGalleryView()
                .environment(purchases)
                .onAppear { GamepadInput.shared.purchases = purchases }
        }
        .backgroundTask(.appRefresh(BackgroundRefresh.taskID)) {
            await BackgroundRefresh.run()
            BackgroundRefresh.scheduleNext()
        }
    }
}
