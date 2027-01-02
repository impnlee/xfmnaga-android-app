import AVFoundation
import Combine
import MediaPlayer
import UIKit

/// Owns the live stream, the audio session, the lock-screen / Control Center controls
/// and the elapsed-time clock. Mirrors Playback.kt on Android: every play opens a fresh
/// HLS session at the live edge and falls back once to Icecast if HLS cannot connect.
@MainActor
final class RadioPlayer: ObservableObject {

    static let streamURL = URL(string: "https://stream.impnlee.com/xfmnaga/index.m3u8")!
    static let fallbackURL = URL(string: "https://stream.impnlee.com/xfmnaga")!
    static let statusURL = URL(string: "https://stream.impnlee.com/status-json.xsl")!
    private static let trackRefreshInterval: TimeInterval = 20
    /// Shared with the server so it can identify this app and its version.
    private static let userAgent = "xfmnaga-ios/\(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0.0")"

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
    /// Artist and title as published by the station, or nil before the first successful fetch.
    @Published private(set) var nowPlayingTitle: String?

    private let player = AVPlayer()
    private var itemStatusObservation: NSKeyValueObservation?
    private var timeControlObservation: NSKeyValueObservation?
    private var watchdog: DispatchWorkItem?
    private var ticker: Timer?
    private var trackTimer: Timer?
    private var hasPlayed = false
    private var usingFallback = false
    /// True between starting the Icecast fallback and its first playback state update.
    private var switchingToFallback = false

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
        usingFallback = false
        switchingToFallback = false
        start(url: Self.streamURL)
    }

    private func start(url: URL, keepElapsed: Bool = false) {
        activateSession()

        // AVURLAssetHTTPUserAgentKey is public since iOS 16 and also covers the segments.
        let asset = AVURLAsset(url: url, options: [AVURLAssetHTTPUserAgentKey: Self.userAgent])
        let item = AVPlayerItem(asset: asset)
        itemStatusObservation = item.observe(\.status, options: [.new]) { [weak self] observed, _ in
            guard observed.status == .failed else { return }
            Task { @MainActor in
                guard let self, observed === self.player.currentItem else { return }
                self.fail()
            }
        }

        player.replaceCurrentItem(with: item)
        player.play()
        hasPlayed = true
        if !keepElapsed { startedAt = nil }
        status = .connecting
        scheduleWatchdog()
        updateNowPlaying()
    }

    func pause() {
        watchdog?.cancel()
        watchdog = nil
        switchingToFallback = false
        stopTrackUpdates()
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
            switchingToFallback = false
            startTrackUpdates()
            if startedAt == nil {
                startedAt = Date()
                startTicker()
            }
            if status != .playing {
                status = .playing
                updateNowPlaying()
            }
        case .waitingToPlayAtSpecifiedRate:
            switchingToFallback = false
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
                } else if !switchingToFallback {
                    // Ignore a paused callback left over from the HLS item the fallback replaced.
                    stopTrackUpdates()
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
        if !usingFallback {
            usingFallback = true
            switchingToFallback = true
            watchdog?.cancel()
            watchdog = nil
            start(url: Self.fallbackURL, keepElapsed: true)
            return
        }
        watchdog?.cancel()
        watchdog = nil
        switchingToFallback = false
        stopTrackUpdates()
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

    // MARK: - Now playing

    /// Polls status-json.xsl only while audio plays, the same way the Android service does.
    private func startTrackUpdates() {
        guard trackTimer == nil else { return }
        refreshTrack()
        trackTimer = Timer.scheduledTimer(withTimeInterval: Self.trackRefreshInterval, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.refreshTrack() }
        }
    }

    private func stopTrackUpdates() {
        trackTimer?.invalidate()
        trackTimer = nil
    }

    /// Re-reads the title. A failed or empty response leaves the previous value in place.
    private func refreshTrack() {
        var request = URLRequest(url: Self.statusURL)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 8
        request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
        request.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        URLSession.shared.dataTask(with: request) { data, response, _ in
            guard
                let data,
                let http = response as? HTTPURLResponse,
                http.statusCode == 200,
                let title = Self.parseTitle(from: data)
            else { return }
            Task { @MainActor [weak self] in
                guard let self, self.nowPlayingTitle != title else { return }
                self.nowPlayingTitle = title
                self.updateNowPlaying()
            }
        }.resume()
    }

    /// Reads `icestats.source[].title` for this station's mount (object or array form).
    nonisolated private static func parseTitle(from data: Data) -> String? {
        guard
            let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let icestats = root["icestats"] as? [String: Any],
            let source = icestats["source"]
        else { return nil }

        let mounts: [[String: Any]]
        if let list = source as? [[String: Any]] {
            mounts = list
        } else if let single = source as? [String: Any] {
            mounts = [single]
        } else {
            return nil
        }

        let wantedMount = "/xfmnaga"
        let mount = mounts.first { ($0["mount"] as? String) == wantedMount } ?? mounts.first
        guard let raw = mount?["title"] as? String else { return nil }
        let title = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return title.isEmpty ? nil : title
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
        let track = isActive ? nowPlayingTitle : nil
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track ?? "X FM Naga — Live",
            MPMediaItemPropertyArtist: track != nil ? "X FM Naga" : "Naga City's One and Only Hit Music Station",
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
