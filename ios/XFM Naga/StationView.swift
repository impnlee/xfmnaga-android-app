import MediaPlayer
import SwiftUI
import UIKit

// MARK: - Brand tokens (same values as Theme.kt)

enum XFM {
    static let red = Color(hex: 0xE4002B)
    static let redBright = Color(hex: 0xFF2B4D)
    static let redDeep = Color(hex: 0xA3001C)
    static let ink = Color(hex: 0x1B0710)
    static let inkSoft = Color(hex: 0x6B5560)
}

extension Color {
    init(hex: UInt32) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: 1
        )
    }
}

// MARK: - Screen

struct StationView: View {
    @StateObject private var radio = RadioPlayer()

    var body: some View {
        GeometryReader { geo in
            let contentWidth = min(geo.size.width, 720) - 40

            ZStack(alignment: .topTrailing) {
                StationBackground()
                    .ignoresSafeArea()

                Text("X")
                    .font(.system(size: geo.size.width * 0.58, weight: .black))
                    .foregroundColor(.white.opacity(0.07))
                    .offset(x: geo.size.width * 0.12, y: -geo.size.width * 0.16)
                    .allowsHitTesting(false)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        TopBar(playing: radio.status == .playing)
                            .padding(.top, 18)

                        Text("LIVE FROM THE HEART OF BICOL")
                            .font(.system(size: 11, weight: .heavy))
                            .tracking(2.2)
                            .foregroundColor(.white.opacity(0.74))
                            .padding(.top, 30)

                        HeroTitle(maxWidth: contentWidth)
                            .padding(.top, 14)

                        PlayerCard(radio: radio, compact: contentWidth < 380)
                            .padding(.top, 26)

                        FactsRow(compact: geo.size.width < 480)
                            .padding(.top, 18)

                        Spacer(minLength: 28)
                    }
                    .padding(.horizontal, 20)
                    .frame(maxWidth: 720)
                    .frame(maxWidth: .infinity)
                }
            }
        }
        .preferredColorScheme(.dark)
        .tint(XFM.red)
    }
}

struct StationBackground: View {
    var body: some View {
        ZStack {
            LinearGradient(
                colors: [Color(hex: 0xEC1231), Color(hex: 0xD40024), Color(hex: 0x9B0018)],
                startPoint: UnitPoint(x: 0.72, y: 0),
                endPoint: UnitPoint(x: 0.28, y: 1)
            )
            RadialGradient(
                colors: [Color(hex: 0xFF5570), .clear],
                center: UnitPoint(x: 0.88, y: -0.12),
                startRadius: 0,
                endRadius: 420
            )
            RadialGradient(
                colors: [XFM.redDeep, .clear],
                center: UnitPoint(x: -0.1, y: 1.05),
                startRadius: 0,
                endRadius: 380
            )
        }
    }
}

// MARK: - Top bar

struct TopBar: View {
    let playing: Bool

    var body: some View {
        HStack {
            Image("XFMX")
                .resizable()
                .scaledToFill()
                .frame(width: 52, height: 52)
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .accessibilityLabel("X FM Naga")

            Spacer()

            LiveChip(playing: playing)
        }
    }
}

struct LiveChip: View {
    let playing: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: !playing)) { context in
            let phase = 0.5 + 0.5 * sin(context.date.timeIntervalSinceReferenceDate * 2 * .pi / 1.8)

            HStack(spacing: 8) {
                Circle()
                    .fill(playing ? XFM.red : Color.white)
                    .frame(width: 7, height: 7)
                    .opacity(playing ? 0.35 + 0.65 * phase : 1)

                Text("LIVE")
                    .font(.system(size: 11, weight: .heavy))
                    .tracking(1.8)
                    .foregroundColor(playing ? XFM.red : .white)
            }
            .padding(.horizontal, 13)
            .padding(.vertical, 7)
            .background(Capsule().fill(playing ? Color.white : Color.white.opacity(0.14)))
            .overlay(
                Capsule().stroke(Color.white.opacity(playing ? 1 : 0.28), lineWidth: 1)
            )
        }
    }
}

// MARK: - Hero

struct HeroTitle: View {
    let maxWidth: CGFloat

    private let lines = ["Naga City's", "One & Only", "Hit Music Station"]

    var body: some View {
        let size = fittedSize()

        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                Group {
                    if index == lines.count - 1 {
                        OutlinedText(
                            text: line.uppercased(),
                            fontSize: size,
                            strokeWidth: 5
                        )
                    } else {
                        Text(line.uppercased())
                            .font(.system(size: size, weight: .black))
                            .kerning(-0.02 * size)
                            .foregroundColor(.white)
                    }
                }
                .frame(height: size * 0.93, alignment: .leading)
            }
        }
    }

    /// Shrinks until every headline line fits on one line, like the web clamp() does.
    private func fittedSize() -> CGFloat {
        var size: CGFloat = 46
        while size > 20 {
            let font = UIFont.systemFont(ofSize: size, weight: .black)
            let widest = lines.reduce(CGFloat(0)) { widest, line in
                let width = (line.uppercased() as NSString).size(
                    withAttributes: [.font: font, .kern: -0.02 * size]
                ).width
                return max(widest, width)
            }
            if widest <= maxWidth { return size }
            size -= 1
        }
        return size
    }
}

/// Hollow uppercase text for the last headline line (Core Text stroke via UILabel).
struct OutlinedText: UIViewRepresentable {
    let text: String
    let fontSize: CGFloat
    let strokeWidth: CGFloat

    func makeUIView(context: Context) -> UILabel {
        let label = UILabel()
        label.numberOfLines = 1
        label.backgroundColor = .clear
        label.setContentHuggingPriority(.required, for: .horizontal)
        label.setContentCompressionResistancePriority(.required, for: .horizontal)
        return label
    }

    func updateUIView(_ label: UILabel, context: Context) {
        label.attributedText = NSAttributedString(
            string: text,
            attributes: [
                .font: UIFont.systemFont(ofSize: fontSize, weight: .black),
                .kern: -0.02 * fontSize,
                .strokeColor: UIColor.white,
                .strokeWidth: strokeWidth,
                .foregroundColor: UIColor.clear
            ]
        )
    }
}

// MARK: - Player card

struct PlayerCard: View {
    @ObservedObject var radio: RadioPlayer
    let compact: Bool

    var body: some View {
        Group {
            if compact {
                VStack(alignment: .leading, spacing: 16) {
                    Artwork(playing: radio.status == .playing, size: 88)
                    PlayerDetails(radio: radio)
                }
            } else {
                HStack(alignment: .center, spacing: 20) {
                    Artwork(playing: radio.status == .playing, size: 112)
                    PlayerDetails(radio: radio)
                }
            }
        }
        .padding(compact ? 18 : 20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 28, style: .continuous)
                .fill(Color.white)
        )
        .shadow(color: .black.opacity(0.22), radius: 24, x: 0, y: 14)
    }
}

struct Artwork: View {
    let playing: Bool
    let size: CGFloat

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            Image("XFMLogo")
                .resizable()
                .scaledToFit()
                .padding(size * 0.09)
                .frame(width: size, height: size)
                .background(Color.white)
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .stroke(XFM.ink.opacity(0.08), lineWidth: 1)
                )

            EqualizerBadge(playing: playing)
                .padding(7)
        }
        .frame(width: size, height: size)
    }
}

struct EqualizerBadge: View {
    let playing: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 24.0, paused: !playing)) { context in
            let time = context.date.timeIntervalSinceReferenceDate

            HStack(alignment: .bottom, spacing: 2) {
                ForEach(0..<5, id: \.self) { index in
                    let wave = 0.5 + 0.5 * sin(time * (2.0 + Double(index) * 0.35) + Double(index) * 0.8)
                    RoundedRectangle(cornerRadius: 2)
                        .fill(Color.white)
                        .frame(width: 2.5, height: playing ? 3 + 7 * wave : 3)
                }
            }
            .padding(.horizontal, 5)
            .padding(.vertical, 4)
            .background(
                RoundedRectangle(cornerRadius: 7, style: .continuous).fill(XFM.red)
            )
        }
    }
}

struct PlayerDetails: View {
    @ObservedObject var radio: RadioPlayer

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                Text("ON AIR")
                    .font(.system(size: 10, weight: .black))
                    .tracking(1.6)
                    .foregroundColor(.white)
                    .padding(.horizontal, 9)
                    .padding(.vertical, 4)
                    .background(
                        RoundedRectangle(cornerRadius: 6, style: .continuous).fill(XFM.red)
                    )

                Text(Self.formatTime(radio.elapsedSeconds))
                    .font(.system(size: 12, weight: .bold))
                    .tracking(1)
                    .monospacedDigit()
                    .foregroundColor(XFM.inkSoft)
            }

            Text("X FM Naga City, Philippines")
                .font(.system(size: 20, weight: .black))
                .foregroundColor(XFM.ink)
                .padding(.top, 8)
                .fixedSize(horizontal: false, vertical: true)

            Text(radio.isActive ? (radio.nowPlayingTitle ?? radio.statusText) : radio.statusText)
                .font(.system(size: 13))
                .foregroundColor(XFM.inkSoft)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.top, 4)

            HStack(spacing: 14) {
                PlayButton(radio: radio)
                VolumeControls(radio: radio)
            }
            .padding(.top, 14)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    static func formatTime(_ totalSeconds: Int) -> String {
        let safe = max(0, totalSeconds)
        return String(format: "%02d:%02d", safe / 60, safe % 60)
    }
}

struct PlayButton: View {
    @ObservedObject var radio: RadioPlayer

    private var label: String {
        if radio.isActive { return "Pause the live stream" }
        if radio.status == .failed { return "Retry the live stream" }
        return "Play the live stream"
    }

    var body: some View {
        Button(action: radio.toggle) {
            ZStack {
                Circle()
                    .fill(XFM.red)
                    .frame(width: 60, height: 60)

                switch radio.status {
                case .connecting, .buffering:
                    ProgressView()
                        .progressViewStyle(CircularProgressViewStyle(tint: .white))
                        .scaleEffect(1.1)
                case .playing:
                    HStack(spacing: 6) {
                        Capsule().fill(Color.white).frame(width: 4.5, height: 26)
                        Capsule().fill(Color.white).frame(width: 4.5, height: 26)
                    }
                default:
                    Image(systemName: "play.fill")
                        .font(.system(size: 23, weight: .bold))
                        .foregroundColor(.white)
                        .offset(x: 2)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

struct VolumeControls: View {
    @ObservedObject var radio: RadioPlayer

    var body: some View {
        HStack(spacing: 10) {
            Button(action: radio.toggleMute) {
                Image(systemName: radio.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundColor(XFM.ink)
                    .frame(width: 34, height: 34)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(XFM.ink.opacity(0.06))
                    )
            }
            .buttonStyle(.plain)
            .accessibilityLabel(radio.isMuted ? "Unmute" : "Mute")

            SystemVolumeSlider()
                .frame(height: 28)
        }
    }
}

/// The device's media volume slider (`MPVolumeView`) — iOS has no public API to set
/// system volume, so the slider itself is what changes it.
struct SystemVolumeSlider: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView {
        let view = MPVolumeView(frame: .zero)
        view.showsRouteButton = false
        view.tintColor = UIColor(XFM.red)
        return view
    }

    func updateUIView(_ view: MPVolumeView, context: Context) {}
}

// MARK: - Facts

struct FactsRow: View {
    let compact: Bool

    private let facts: [(String, String)] = [
        ("Location", "Naga City, Camarines Sur"),
        ("Format", "Hit Music & OPM"),
        ("On Air", "24/7 Live")
    ]

    var body: some View {
        if compact {
            VStack(spacing: 10) {
                ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                    FactItem(label: fact.0, value: fact.1, inline: true)
                }
            }
        } else {
            HStack(spacing: 10) {
                ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                    FactItem(label: fact.0, value: fact.1, inline: false)
                }
            }
        }
    }
}

struct FactItem: View {
    let label: String
    let value: String
    let inline: Bool

    var body: some View {
        Group {
            if inline {
                HStack {
                    FactLabel(label)
                    Spacer(minLength: 12)
                    FactValue(value)
                }
            } else {
                VStack(alignment: .leading, spacing: 6) {
                    FactLabel(label)
                    FactValue(value)
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color.white.opacity(0.10))
        )
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Color.white.opacity(0.28), lineWidth: 1)
        )
    }
}

struct FactLabel: View {
    let label: String

    var body: some View {
        Text(label.uppercased())
            .font(.system(size: 10, weight: .heavy))
            .tracking(1.8)
            .foregroundColor(.white.opacity(0.74))
    }
}

struct FactValue: View {
    let value: String

    var body: some View {
        Text(value)
            .font(.system(size: 14, weight: .bold))
            .foregroundColor(.white)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct StationView_Previews: PreviewProvider {
    static var previews: some View {
        StationView()
    }
}
