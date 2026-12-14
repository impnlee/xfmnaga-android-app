import AVFoundation
import Combine
import MediaPlayer
import UIKit

/// Owns the live stream, the audio session, the lock-screen / Control Center controls
/// and the elapsed-time clock. Mirrors Playback.kt on Android: every play opens a fresh
/// connection to the Icecast live edge.
@MainActor
final class RadioPlayer: ObservableObject {

    static let streamURL = URL(string: "https://stream.impnlee.com/xfmnaga")!

    enum Status: Equatable {
        case idle
        case connecting
        case buffering
        case playing
        case paused
        case failed
    }

    @Published private(set) var status: Status = .idle
    @Published private(set) var startedAt: Date?
    @Published private(set) var elapsedSeconds = 0
    @Published private(set) var isMuted = false

    private let player = AVPlayer()
    private var itemStatusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var watchdog: DispatchWorkItem?
    private var ticker: Timer?
    private var hasPlayed = false

    var isActive: Bool {
        status == .connecting || status == .buffering || status == .playing
    }

    var statusText: String {
        switch status {
        case .idle: return "Tap play to listen live."
        case .connecting: return "Connecting to the live stream…"
        case .buffering: return "Buffering — holding the live feed…"
        case .playing: return "You're listening live from Naga City."
        case .paused: return "Paused — tap play to rejoin the live broadcast."
        case .failed: return "Stream unavailable right now. Check your connection and try again."
        }
    }

    init() {
        player.automaticallyWaitsToMinimizeStalling = true

        timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            Task { @MainActor in self?.timeControlChanged(status) }
        }

        configureAudioSession()
        configureRemoteCommands()

        NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            let info = notification.userInfo
            Task { @MainActor in self?.applyInterruption(info) }
        }

        NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            let info = notification.userInfo
            Task { @MainActor in self?.applyRouteChange(info) }
        }

        NotificationCenter.default.addObserver(
            forName: AVPlayerItem.failedToPlayToEndTimeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            let item = notification.object as? AVPlayerItem
            Task { @MainActor in self?.applyItemFailure(item) }
        }
    }

    // MARK: - Transport

    func toggle() {
        if isActive { pause() } else { play() }
    }

    func play() {
        activateSession()

        let item = AVPlayerItem(url: Self.streamURL)
        itemStatusObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            guard item.status == .failed else { return }
            Task { @MainActor in self?.fail() }
        }

        player.replaceCurrentItem(with: item)
        player.play()
        hasPlayed = true
        startedAt = nil
        status = .connecting
        scheduleWatchdog()
        updateNowPlaying()
    }

    func pause() {
        watchdog?.cancel()
        watchdog = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        startedAt = nil
        stopTicker()
        elapsedSeconds = 0
        status = .paused
        updateNowPlaying()
    }

    func toggleMute() {
        isMuted.toggle()
        player.volume = isMuted ? 0 : 1
    }

    // MARK: - State

    private func timeControlChanged(_ timeControl: AVPlayer.TimeControlStatus) {
        switch timeControl {
        case .playing:
            watchdog?.cancel()
            watchdog = nil
            if startedAt == nil {
                startedAt = Date()
                startTicker()
            }
            if status != .playing {
                status = .playing
                updateNowPlaying()
            }
        case .waitingToPlayAtSpecifiedRate:
            if startedAt == nil {
                status = .connecting
            } else {
                status = .buffering
            }
            scheduleWatchdog()
        case .paused:
            if status == .connecting || status == .buffering || status == .playing {
                if player.currentItem?.status == .failed {
                    fail()
                } else {
                    status = hasPlayed ? .paused : .idle
                    startedAt = nil
                    stopTicker()
                    elapsedSeconds = 0
                }
            }
        @unknown default:
            break
        }
    }

    private func fail() {
        watchdog?.cancel()
        watchdog = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        startedAt = nil
        stopTicker()
        elapsedSeconds = 0
        status = .failed
        updateNowPlaying()
    }

    private func scheduleWatchdog() {
        watchdog?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            Task { @MainActor in
                guard self.status == .connecting || self.status == .buffering else { return }
                self.fail()
            }
        }
        watchdog = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: work)
    }

    private func startTicker() {
        stopTicker()
        ticker = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, let startedAt = self.startedAt else { return }
                self.elapsedSeconds = max(0, Int(Date().timeIntervalSince(startedAt)))
            }
        }
    }

    private func stopTicker() {
        ticker?.invalidate()
        ticker = nil
    }

    // MARK: - Audio session

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
    }

    private func activateSession() {
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    private func applyInterruption(_ info: [AnyHashable: Any]?) {
        guard
            let raw = info?[AVAudioSessionInterruptionTypeKey] as? UInt,
            let type = AVAudioSession.InterruptionType(rawValue: raw)
        else { return }

        switch type {
        case .began:
            if isActive { pause() }
        case .ended:
            let optionsRaw = info?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            let options = AVAudioSession.InterruptionOptions(rawValue: optionsRaw)
            if options.contains(.shouldResume) { play() }
        @unknown default:
            break
        }
    }

    private func applyRouteChange(_ info: [AnyHashable: Any]?) {
        guard
            let raw = info?[AVAudioSessionRouteChangeReasonKey] as? UInt,
            AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable
        else { return }
        // Headphones unplugged: stop instead of blasting the speaker.
        if isActive { pause() }
    }

    private func applyItemFailure(_ item: AVPlayerItem?) {
        guard let item, item === player.currentItem else { return }
        fail()
    }

    // MARK: - Lock screen / Control Center

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()

        center.playCommand.isEnabled = true
        center.pauseCommand.isEnabled = true
        center.togglePlayPauseCommand.isEnabled = true

        _ = center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, !self.isActive else { return }
                self.play()
            }
            return .success
        }

        _ = center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in
                guard let self, self.isActive else { return }
                self.pause()
            }
            return .success
        }

        _ = center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor in self?.toggle() }
            return .success
        }
    }

    private func updateNowPlaying() {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: "X FM Naga — Live",
            MPMediaItemPropertyArtist: "Naga City's One and Only Hit Music Station",
            MPMediaItemPropertyAlbumTitle: "X FM Naga City, Philippines",
            MPNowPlayingInfoPropertyIsLiveStream: true,
            MPNowPlayingInfoPropertyPlaybackRate: isActive ? 1.0 : 0.0
        ]

        if let art = UIImage(named: "XFMLogo") {
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: art.size) { _ in art }
        }

        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = isActive ? .playing : .paused
    }
}
