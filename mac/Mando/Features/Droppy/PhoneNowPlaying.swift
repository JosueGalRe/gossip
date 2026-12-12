import AppKit
import MediaPlayer

/// The phone's song as this Mac's Now Playing session while the Droppy droplet is connected (this fork).
///
/// Droppy's player follows the system's Now Playing app and lets a droplet that claims that app's bundle fill in the
/// rest (the queue, shuffle, repeat, the phone's own artwork). Gossip published no session of its own, so any other
/// player on the Mac, even a paused one, took Droppy's player from the phone. While the phone plays and a droplet is
/// connected, Gossip is that session: title, artist, artwork, position and rate from the phone, and the system's remote
/// commands (media keys, Control Center, Droppy's buttons) sent to the phone. Cleared when the song or the droplet goes.
final class PhoneNowPlaying {
    private let media: MediaControlManager
    private var isActive = false
    private var artworkData: Data?
    private var artwork: MPMediaItemArtwork?

    init(media: MediaControlManager) {
        self.media = media
    }

    /// Main queue only.
    func update(_ state: NowPlayingState?, enabled: Bool) {
        guard enabled, let state, !state.title.trimmingCharacters(in: .whitespaces).isEmpty else {
            clear()
            return
        }
        if !isActive {
            registerCommands()
            isActive = true
        }
        if state.artworkData != artworkData {
            artworkData = state.artworkData
            artwork = state.artworkData.flatMap(NSImage.init(data:)).map { image in
                MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            }
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: state.title,
            MPMediaItemPropertyArtist: state.artist,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(state.positionMs) / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: state.isPlaying ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        if state.durationMs > 0 { info[MPMediaItemPropertyPlaybackDuration] = Double(state.durationMs) / 1000 }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = info
        center.playbackState = state.isPlaying ? .playing : .paused
    }

    private func clear() {
        guard isActive else { return }
        isActive = false
        for command in commands { command.removeTarget(nil) }
        let center = MPNowPlayingInfoCenter.default()
        center.nowPlayingInfo = nil
        center.playbackState = .stopped
        artworkData = nil
        artwork = nil
    }

    private var commands: [MPRemoteCommand] {
        let center = MPRemoteCommandCenter.shared()
        return [center.playCommand, center.pauseCommand, center.togglePlayPauseCommand, center.nextTrackCommand,
                center.previousTrackCommand, center.changePlaybackPositionCommand]
    }

    private func registerCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in self?.send(.play) ?? .commandFailed }
        center.pauseCommand.addTarget { [weak self] _ in self?.send(.pause) ?? .commandFailed }
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            return self.send(self.media.nowPlaying?.isPlaying == true ? .pause : .play)
        }
        center.nextTrackCommand.addTarget { [weak self] _ in self?.send(.next) ?? .commandFailed }
        center.previousTrackCommand.addTarget { [weak self] _ in self?.send(.previous) ?? .commandFailed }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let self, let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            // A seek travels with the command that keeps the current state, as the droplet's do.
            return self.send(self.media.nowPlaying?.isPlaying == true ? .play : .pause,
                             seekMs: max(0, Int(event.positionTime * 1000)))
        }
    }

    private func send(_ action: MediaCommandAction, seekMs: Int? = nil) -> MPRemoteCommandHandlerStatus {
        guard media.nowPlaying != nil else { return .noActionableNowPlayingItem }
        media.sendCommand(action, seekMs: seekMs)
        return .success
    }
}
