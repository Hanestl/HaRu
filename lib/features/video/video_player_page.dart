import 'dart:async';

import 'package:better_player/better_player.dart';
import 'package:cached_network_image/cached_network_image.dart';
import 'package:flule34/l10n/ui_localization.dart';
import 'package:flutter/foundation.dart'
    show ValueListenable, ValueNotifier, visibleForTesting;
import 'package:flutter/gestures.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';

import '../../app/providers.dart';
import '../../core/api/rule34video_api.dart';
import '../../core/models/content_source.dart';
import '../../core/models/video_models.dart';
import '../../core/security/error_redaction.dart';
import '../../core/services/media_volume_service.dart';
import '../../core/services/network_status_service.dart';
import '../../core/services/playback_foreground_service.dart';
import '../../core/services/screen_wake_lock_service.dart';
import '../../core/services/translation_service.dart';
import '../../shared/error_view.dart';
import '../../shared/localized_translation_text.dart';
import '../../shared/scroll_to_top_overlay.dart';
import '../../shared/transient_focus.dart';
import '../playback/data/playback_repository.dart';
import '../settings/domain/app_settings.dart';
import '../settings/domain/quality_selection.dart';

int videoPreCacheSizeForNetwork(NetworkClass network) {
  return switch (network) {
    NetworkClass.wifi => 16 * 1024 * 1024,
    NetworkClass.mobile => 6 * 1024 * 1024,
    NetworkClass.other => 10 * 1024 * 1024,
    NetworkClass.offline => 0,
  };
}

int playlistVideoPreCacheSizeForNetwork(NetworkClass network) {
  return switch (network) {
    NetworkClass.wifi => 96 * 1024 * 1024,
    NetworkClass.mobile => 32 * 1024 * 1024,
    NetworkClass.other => 64 * 1024 * 1024,
    NetworkClass.offline => 0,
  };
}

const videoBufferingConfiguration = BufferingConfiguration(
  minBufferMs: 45000,
  maxBufferMs: 180000,
  bufferForPlaybackMs: 1500,
  bufferForPlaybackAfterRebufferMs: 8000,
);

final class VerifiedSeekResult {
  const VerifiedSeekResult({required this.position, required this.matched});

  final Duration position;
  final bool matched;
}

String mediaSourceDiagnostic(VideoSource source) {
  final uri = Uri.tryParse(source.url);
  final scheme = uri?.scheme.isNotEmpty == true ? uri!.scheme : 'unknown';
  final host = uri?.host.isNotEmpty == true ? uri!.host : 'unknown';
  return 'label=${source.label}, scheme=$scheme, host=$host';
}

String playerErrorDiagnostic(Object? error) {
  final safeError = redactSensitiveText(error, maxLength: 1200);
  return safeError.replaceAllMapped(
    RegExp(r'''https?://[^\s"'<>]+''', caseSensitive: false),
    (match) {
      final uri = Uri.tryParse(match.group(0)!);
      if (uri == null || uri.host.isEmpty) return '<redacted-url>';
      return '${uri.scheme}://${uri.host}/<redacted>';
    },
  );
}

VideoSource? selectRecoveryVideoSource(
  List<VideoSource> sources, {
  required VideoSource failedSource,
  required Set<String> failedUrls,
}) {
  final candidates = sources
      .where((source) => !failedUrls.contains(source.url))
      .toList(growable: false);
  for (final source in candidates) {
    if (source.label == failedSource.label) return source;
  }
  final failedQuality = _sourceQuality(failedSource.label);
  if (failedQuality != null) {
    final lower =
        candidates
            .where((source) {
              final quality = _sourceQuality(source.label);
              return quality != null && quality < failedQuality;
            })
            .toList(growable: false)
          ..sort(
            (left, right) =>
                _sourceQuality(right.label)!
                    .compareTo(_sourceQuality(left.label)!),
          );
    if (lower.isNotEmpty) return lower.first;
  }
  return candidates.firstOrNull;
}

int? _sourceQuality(String label) {
  final match = RegExp(r'(\d{3,4})').firstMatch(label);
  return match == null ? null : int.tryParse(match.group(1)!);
}

Future<VerifiedSeekResult> verifyPlayerSeek({
  required Duration target,
  required Future<void> Function(Duration position) seek,
  required Future<Duration?> Function() readActualPosition,
  List<Duration> verificationDelays = const [
    Duration.zero,
    Duration(milliseconds: 160),
    Duration(milliseconds: 360),
  ],
  int attempts = 2,
  Duration tolerance = const Duration(seconds: 2),
}) async {
  final normalizedTarget = target < Duration.zero ? Duration.zero : target;
  for (var attempt = 0; attempt < attempts; attempt += 1) {
    await seek(normalizedTarget);
    for (final delay in verificationDelays) {
      if (delay > Duration.zero) {
        await Future<void>.delayed(delay);
      }
      final actual = await readActualPosition();
      if (actual != null && (actual - normalizedTarget).abs() <= tolerance) {
        return VerifiedSeekResult(position: actual, matched: true);
      }
    }
  }
  final actual = await readActualPosition() ?? Duration.zero;
  await seek(actual);
  return VerifiedSeekResult(position: actual, matched: false);
}

NotificationConfiguration playbackNotificationConfiguration({
  required bool showNotification,
}) {
  return NotificationConfiguration(
    showNotification: showNotification,
    title: '正在播放媒体',
    author: '点击返回应用',
    imageUrl: null,
    notificationChannelName: 'flule34_media_private',
    activityName: 'MainActivity',
  );
}

String videoCacheKey(
  String videoId,
  VideoSource source, {
  String siteId = 'rule34video',
}) {
  final quality = source.label.replaceAll(RegExp(r'[^0-9A-Za-z]+'), '_');
  final sourceId = siteId == 'rule34video' ? videoId : '${siteId}_$videoId';
  return 'flule34_${sourceId}_$quality';
}

double videoFullScreenAspectRatio(
  Size screenSize,
  FullscreenOrientationPreference preference,
) {
  final current = screenSize.width / screenSize.height;
  if (preference == FullscreenOrientationPreference.landscape && current < 1) {
    return 1 / current;
  }
  return current;
}

bool initialVideoControlsVisible(bool isFullScreen) => !isFullScreen;

bool videoControlsVisibleAfterFullscreenEvent(
  PlayerEventType event,
  bool current,
) {
  return switch (event) {
    PlayerEventType.openFullscreen => false,
    PlayerEventType.hideFullscreen => true,
    _ => current,
  };
}

bool videoControlsUseFullscreenLayoutAfterEvent(
  PlayerEventType event,
  bool current,
) {
  return switch (event) {
    PlayerEventType.hideFullscreen => false,
    _ => current,
  };
}

bool videoControlsAnimateOpacityAfterEvent(PlayerEventType event) {
  return event != PlayerEventType.openFullscreen;
}

enum PlayerGestureAxis { horizontal, vertical }

enum SourceRefreshGate { proceed, waitForActiveRefresh, rejectFailedUrl }

SourceRefreshGate sourceRefreshGate({
  required bool refreshing,
  required bool force,
  required bool previouslyFailed,
}) {
  if (refreshing) {
    return SourceRefreshGate.waitForActiveRefresh;
  }
  if (!force && previouslyFailed) {
    return SourceRefreshGate.rejectFailedUrl;
  }
  return SourceRefreshGate.proceed;
}

PlayerGestureAxis? playerGestureAxisForDelta(
  Offset delta, {
  double threshold = 14,
}) {
  if (delta.distance < threshold) {
    return null;
  }
  return delta.dx.abs() >= delta.dy.abs()
      ? PlayerGestureAxis.horizontal
      : PlayerGestureAxis.vertical;
}

Duration playerGestureTargetPosition({
  required Duration initial,
  required Duration duration,
  required double deltaX,
  required double width,
}) {
  if (width <= 0 || duration <= Duration.zero) {
    return initial;
  }
  final span = duration < const Duration(minutes: 10)
      ? duration
      : const Duration(minutes: 10);
  return Duration(
    milliseconds:
        (initial.inMilliseconds + deltaX / width * span.inMilliseconds)
            .round()
            .clamp(0, duration.inMilliseconds),
  );
}

double playerGestureTargetVolume({
  required double initial,
  required double deltaY,
  required double height,
}) {
  if (height <= 0) {
    return initial.clamp(0.0, 1.0).toDouble();
  }
  return (initial - deltaY / height).clamp(0.0, 1.0).toDouble();
}

double playerProgressStrokeWidth(bool active) => active ? 5 : 3;

bool playerShouldShowBufferingIndicator({
  required bool initialized,
  required bool isPlaying,
  required bool isBuffering,
}) => initialized && isPlaying && isBuffering;

bool playerControlsShouldRebuild({
  required bool visible,
  required bool bufferingChanged,
}) => visible || bufferingChanged;

double playerSpeedIndicatorOpacity(double progress, int index) {
  var phase = progress - index * 0.17;
  while (phase < 0) {
    phase += 1;
  }
  phase %= 1;
  if (phase < 0.22) {
    return 0.18 + (phase / 0.22) * 0.42;
  }
  if (phase < 0.44) {
    return 0.60 - ((phase - 0.22) / 0.22) * 0.42;
  }
  return 0.18;
}

class VideoPlayerHandle {
  bool get isFullScreen => _isFullScreen?.call() ?? false;
  bool get isPlaying => _playing.value;
  bool get isBuffering => _buffering.value;
  bool get canCollapseDetails => _canCollapseDetails.value;
  ValueListenable<bool> get playingListenable => _playing;
  ValueListenable<bool> get bufferingListenable => _buffering;
  ValueListenable<bool> get canCollapseDetailsListenable => _canCollapseDetails;

  final ValueNotifier<bool> _playing = ValueNotifier<bool>(false);
  final ValueNotifier<bool> _buffering = ValueNotifier<bool>(false);
  final ValueNotifier<bool> _canCollapseDetails = ValueNotifier<bool>(false);

  Future<void> pause() async {
    await _pause?.call();
  }

  Future<void> preCache(VideoDetails details, {bool aggressive = false}) async {
    _pendingPreCache = (details: details, aggressive: aggressive);
    await _preCache?.call(details, aggressive);
  }

  Future<void> stopPreCache() async {
    _pendingPreCache = null;
    await _stopPreCache?.call();
  }

  Future<void> Function()? _pause;
  bool Function()? _isFullScreen;
  Future<void> Function(VideoDetails details, bool aggressive)? _preCache;
  Future<void> Function()? _stopPreCache;
  ({VideoDetails details, bool aggressive})? _pendingPreCache;

  void _attach(
    Future<void> Function() pause,
    bool Function() isFullScreen,
    Future<void> Function(VideoDetails details, bool aggressive) preCache,
    Future<void> Function() stopPreCache,
  ) {
    _pause = pause;
    _isFullScreen = isFullScreen;
    _preCache = preCache;
    _stopPreCache = stopPreCache;
    final pending = _pendingPreCache;
    if (pending != null) {
      unawaited(preCache(pending.details, pending.aggressive));
    }
  }

  void _detach(Future<void> Function() pause) {
    if (_pause == pause) {
      _pause = null;
      _isFullScreen = null;
      _preCache = null;
      _stopPreCache = null;
      _setPlaying(false);
      _setBuffering(false);
      _setCanCollapseDetails(false);
    }
  }

  void _setPlaying(bool value) {
    if (_playing.value != value) _playing.value = value;
  }

  void _setBuffering(bool value) {
    if (_buffering.value != value) _buffering.value = value;
  }

  void _setCanCollapseDetails(bool value) {
    if (_canCollapseDetails.value != value) {
      _canCollapseDetails.value = value;
    }
  }

  @visibleForTesting
  void debugSetPlaybackState({required bool playing, required bool buffering}) {
    _setPlaying(playing);
    _setBuffering(buffering);
    _setCanCollapseDetails(!playing && !buffering);
  }

  void dispose() {
    _playing.dispose();
    _buffering.dispose();
    _canCollapseDetails.dispose();
  }
}

class VideoPlayerPage extends ConsumerStatefulWidget {
  const VideoPlayerPage({
    super.key,
    required this.api,
    required this.video,
    required this.sources,
    this.embedded = false,
    this.autoplay,
    this.handle,
    this.looping,
    this.resumePlayback = true,
    this.onFinished,
  });

  final Rule34VideoApi api;
  final VideoItem video;
  final List<VideoSource> sources;
  final bool embedded;
  final bool? autoplay;
  final VideoPlayerHandle? handle;
  final bool? looping;
  final bool resumePlayback;
  final VoidCallback? onFinished;

  @override
  ConsumerState<VideoPlayerPage> createState() => _VideoPlayerPageState();
}

class _VideoPlayerPageState extends ConsumerState<VideoPlayerPage>
    with WidgetsBindingObserver {
  BetterPlayerController? _controller;
  BetterPlayerController? _videoController;
  late final PlaybackRepository _playback;
  late final ScreenWakeLockService _wakeLock;
  final _playbackService = PlatformPlaybackForegroundService();
  late final ScrollToTopController _scrollToTopController;
  late List<VideoSource> _sources;
  late VideoSource _selectedSource;
  final Set<String> _failedUrls = {};
  static const _maxAutomaticSourceRefreshes = 3;
  var _automaticSourceRefreshes = 0;
  var _initializing = true;
  var _refreshingSource = false;
  var _seeking = false;
  var _operation = 0;
  var _lastSavedSecond = -1;
  var _lastKnownPlaying = false;
  var _explicitlyPaused = false;
  var _historyCacheInvalidated = false;
  var _wakeLockEnabled = false;
  var _playbackSpeed = 1.0;
  var _hasPreparedSource = false;
  String? _error;
  var _finishedNotified = false;
  var _switchingVideo = false;
  final Completer<BetterPlayerController> _controllerReady = Completer();
  PlayerDataSource? _preCacheDataSource;
  String? _preCacheKey;
  var _preCacheOperation = 0;
  Stopwatch? _recoveryStopwatch;
  VideoSource? _recoverySource;

  bool get _effectiveLooping =>
      widget.looping ??
      ref.read(appSettingsRepositoryProvider).settings.loopPlayback;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _playback = ref.read(playbackRepositoryProvider);
    _wakeLock = ref.read(screenWakeLockServiceProvider);
    _scrollToTopController = ref.read(scrollToTopControllerProvider);
    _sources = List.of(widget.sources);
    final settings = ref.read(appSettingsRepositoryProvider).settings;
    _selectedSource = selectVideoSource(_sources, settings.playbackQuality);
    widget.handle?._attach(
      _pauseForNavigation,
      () => _controller?.isFullScreen ?? false,
      _preCacheDetails,
      _stopPreCache,
    );
    unawaited(_start());
  }

  @override
  void didUpdateWidget(covariant VideoPlayerPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.handle != widget.handle) {
      oldWidget.handle?._detach(_pauseForNavigation);
      widget.handle?._attach(
        _pauseForNavigation,
        () => _controller?.isFullScreen ?? false,
        _preCacheDetails,
        _stopPreCache,
      );
    }
    if (oldWidget.looping != widget.looping && _controller != null) {
      unawaited(_controller!.setLooping(_effectiveLooping));
    }
    if (oldWidget.video.id != widget.video.id) {
      final previousValue = _videoController?.playerValue;
      if (previousValue?.initialized == true) {
        unawaited(_persistForVideo(oldWidget.video, previousValue!));
      }
      _operation += 1;
      _sources = List.of(widget.sources);
      _selectedSource = selectVideoSource(
        _sources,
        ref.read(appSettingsRepositoryProvider).settings.playbackQuality,
      );
      _failedUrls.clear();
      _automaticSourceRefreshes = 0;
      _initializing = true;
      _refreshingSource = false;
      _switchingVideo = true;
      _error = null;
      _finishedNotified = false;
      _lastSavedSecond = -1;
      _historyCacheInvalidated = false;
      unawaited(_start());
    }
  }

  Future<void> _start() async {
    final settings = ref.read(appSettingsRepositoryProvider).settings;
    final networkFuture = _currentNetworkClass();
    final resumeFuture = _resumePosition();
    final network = await networkFuture;
    final resumePosition = await resumeFuture;
    if (!mounted) {
      return;
    }
    final quality = _qualityForNetwork(settings, network);
    _selectedSource = selectVideoSource(_sources, quality);
    await _setSource(
      _selectedSource,
      resumeAt: resumePosition,
      shouldPlay: widget.autoplay ?? settings.autoplay,
    );
  }

  Future<NetworkClass> _currentNetworkClass() async {
    try {
      return await ref.read(networkStatusServiceProvider).current();
    } catch (_) {
      return NetworkClass.other;
    }
  }

  VideoQualityPreference _qualityForNetwork(
    AppSettings settings,
    NetworkClass network,
  ) {
    if (settings.networkPlaybackPolicy == NetworkPlaybackPolicy.dataSaver) {
      return network == NetworkClass.mobile
          ? VideoQualityPreference.p360
          : VideoQualityPreference.p720;
    }
    if (settings.networkPlaybackPolicy == NetworkPlaybackPolicy.automatic &&
        network == NetworkClass.mobile) {
      final target = settings.playbackQuality.targetHeight;
      return target == null || target > 480
          ? VideoQualityPreference.p480
          : settings.playbackQuality;
    }
    return settings.playbackQuality;
  }

  Future<Duration> _resumePosition() async {
    if (!widget.resumePlayback) {
      return Duration.zero;
    }
    try {
      return await _playback.loadPosition(
            widget.video.id,
            siteId: widget.video.siteId,
          ) ??
          Duration.zero;
    } catch (_) {
      return Duration.zero;
    }
  }

  @override
  void dispose() {
    _scrollToTopController.setSuppressed(false);
    widget.handle?._detach(_pauseForNavigation);
    WidgetsBinding.instance.removeObserver(this);
    _operation += 1;
    _preCacheOperation += 1;
    final preCacheDataSource = _preCacheDataSource;
    final controller = _controller;
    if (preCacheDataSource != null && controller != null) {
      unawaited(controller.stopPreCache(preCacheDataSource));
    }
    final value = _videoController?.playerValue;
    _unbindVideoController();
    if (value != null) {
      unawaited(_persist(value));
    }
    _controller?.dispose(forceDispose: true);
    unawaited(_updateWakeLock(false));
    unawaited(_playbackService.setActive(false));
    super.dispose();
  }

  Future<void> _pauseForNavigation() async {
    final controller = _controller;
    final value = _videoController?.playerValue;
    if (controller == null) {
      return;
    }
    try {
      await controller.pause();
      _explicitlyPaused = true;
      widget.handle?._setPlaying(false);
      widget.handle?._setBuffering(false);
      widget.handle?._setCanCollapseDetails(true);
    } on Object {
      // 路由切换不能因为播放器尚在初始化而被阻断。
    }
    if (value?.initialized == true) {
      await _persist(value!);
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _updatePlaybackService(!_explicitlyPaused && _lastKnownPlaying);
    }
    if (state == AppLifecycleState.inactive ||
        state == AppLifecycleState.detached) {
      return;
    }
    final backgroundPlayback = ref
        .read(appSettingsRepositoryProvider)
        .settings
        .backgroundPlayback;
    if (!backgroundPlayback &&
        (state == AppLifecycleState.paused ||
            state == AppLifecycleState.hidden)) {
      final controller = _controller;
      final value = _videoController?.playerValue;
      if (controller != null && value?.initialized == true) {
        unawaited(controller.pause());
        unawaited(_persist(value!));
      }
    }
  }

  BetterPlayerController _createController() {
    final settings = ref.read(appSettingsRepositoryProvider).settings;
    final screenSize = MediaQuery.sizeOf(context);
    final orientations =
        settings.fullscreenOrientation ==
            FullscreenOrientationPreference.landscape
        ? const [
            DeviceOrientation.landscapeLeft,
            DeviceOrientation.landscapeRight,
          ]
        : const <DeviceOrientation>[];
    return BetterPlayerController(
      PlayerConfiguration(
        autoPlay: false,
        looping: _effectiveLooping,
        aspectRatio: 16 / 9,
        fullScreenAspectRatio: videoFullScreenAspectRatio(
          screenSize,
          settings.fullscreenOrientation,
        ),
        fit: BoxFit.contain,
        expandToFill: true,
        handleLifecycle: false,
        autoDispose: false,
        useRootNavigator: true,
        allowedScreenSleep: !settings.keepScreenAwake,
        deviceOrientationsOnFullScreen: orientations,
        deviceOrientationsAfterFullScreen: const [],
        systemOverlaysAfterFullScreen: SystemUiOverlay.values,
        controlsConfiguration: PlayerControlsConfiguration(
          playerTheme: PlayerTheme.custom,
          controlsHideTime: const Duration(seconds: 3),
          customControlsBuilder: (controller, onVisibilityChanged) {
            return _FluleVideoControls(
              controller: controller,
              title: ref
                  .read(translationServiceProvider)
                  .renderTitle(
                    widget.video.id,
                    widget.video.title,
                    siteId: widget.video.siteId,
                  ),
              sources: _sources,
              selectedSource: _selectedSource,
              onSourceChanged: _changeSource,
              onSeek: _seekVerified,
              onVisibilityChanged: onVisibilityChanged,
              mediaVolume: ref.read(mediaVolumeServiceProvider),
              showBackButton: widget.embedded,
            );
          },
        ),
        errorBuilder: (context, message) => _PlayerError(
          message: redactSensitiveText(message),
          onRetry: _manualRetry,
        ),
      ),
    )..addEventsListener(_onBetterPlayerEvent);
  }

  Future<bool> _setSource(
    VideoSource source, {
    Duration? resumeAt,
    bool? shouldPlay,
    bool allowRefresh = true,
  }) async {
    final operation = ++_operation;
    _explicitlyPaused = false;
    widget.handle?._setPlaying(false);
    widget.handle?._setBuffering(true);
    widget.handle?._setCanCollapseDetails(false);
    final previousValue = _videoController?.playerValue;
    final targetPosition = resumeAt ?? previousValue?.position ?? Duration.zero;
    final continuePlaying =
        shouldPlay ?? previousValue?.isPlaying ?? _lastKnownPlaying;
    final targetSpeed = previousValue?.speed ?? _playbackSpeed;
    if (mounted) {
      setState(() {
        _selectedSource = source;
        _initializing = true;
        _error = null;
      });
    }

    try {
      final headers = await widget.api.mediaHeadersFor(widget.video);
      final settings = ref.read(appSettingsRepositoryProvider).settings;
      final controller = _controller ??= _createController();
      if (!_controllerReady.isCompleted) {
        _controllerReady.complete(controller);
      }
      final dataSource = PlayerDataSource.network(
        source.url,
        headers: headers,
        cacheConfiguration: CacheConfiguration(
          useCache: true,
          maxCacheSize: 1024 * 1024 * 1024,
          maxCacheFileSize: 512 * 1024 * 1024,
          key: videoCacheKey(
            widget.video.id,
            source,
            siteId: widget.video.siteId,
          ),
        ),
        bufferingConfiguration: videoBufferingConfiguration,
        notificationConfiguration: playbackNotificationConfiguration(
          showNotification: settings.backgroundPlayback,
        ),
      );
      _finishedNotified = false;
      await controller.setupDataSource(dataSource);
      if (!mounted || operation != _operation) {
        return false;
      }
      _bindVideoController();
      _hasPreparedSource = true;
      final duration = _videoController?.playerValue?.duration;
      if (_videoController == null || duration == null) {
        throw StateError('播放器初始化后未提供视频时长。');
      }
      final safeTarget = targetPosition < duration
          ? targetPosition
          : Duration(
              milliseconds: (duration.inMilliseconds - 1000).clamp(
                0,
                duration.inMilliseconds,
              ),
            );
      await controller.setLooping(_effectiveLooping);
      await controller.setSpeed(targetSpeed);
      var actualStart = Duration.zero;
      if (safeTarget > Duration.zero) {
        final result = await _seekVerified(safeTarget);
        actualStart = result.position;
      }
      if (continuePlaying) {
        _explicitlyPaused = false;
        widget.handle?._setPlaying(true);
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(false);
        await controller.play();
      } else {
        _explicitlyPaused = true;
        widget.handle?._setPlaying(false);
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(true);
      }
      _lastSavedSecond = actualStart.inSeconds;
      _lastKnownPlaying = continuePlaying;
      _playbackSpeed = targetSpeed;
      setState(() {
        _selectedSource = source;
        _initializing = false;
        _switchingVideo = false;
        _error = null;
      });
      if (!mounted) {
        return false;
      }
      return true;
    } catch (error) {
      widget.handle?._setPlaying(false);
      widget.handle?._setBuffering(false);
      widget.handle?._setCanCollapseDetails(false);
      unawaited(
        ref
            .read(appLogServiceProvider)
            .warning(
              '播放器装载失败：${mediaSourceDiagnostic(source)}；'
              '${playerErrorDiagnostic(error)}',
              component: 'video_player',
            ),
      );
      if (!mounted || operation != _operation) {
        return false;
      }
      if (allowRefresh) {
        return _refreshSources(
          failedSource: source,
          resumeAt: targetPosition,
          shouldPlay: continuePlaying,
        );
      }
      setState(() {
        _initializing = false;
        _switchingVideo = false;
        _error = '无法播放此视频源：${friendlyErrorMessage(error)}';
      });
      return false;
    }
  }

  Future<void> _preCacheDetails(VideoDetails details, bool aggressive) async {
    final operation = ++_preCacheOperation;
    late final BetterPlayerController controller;
    try {
      controller = await _controllerReady.future.timeout(
        const Duration(seconds: 5),
      );
    } on TimeoutException {
      return;
    }
    if (!mounted ||
        operation != _preCacheOperation ||
        details.sources.isEmpty) {
      return;
    }
    final network = await _currentNetworkClass();
    if (!mounted ||
        operation != _preCacheOperation ||
        network == NetworkClass.offline) {
      return;
    }
    final settings = ref.read(appSettingsRepositoryProvider).settings;
    final source = selectVideoSource(
      details.sources,
      _qualityForNetwork(settings, network),
    );
    final key = videoCacheKey(
      details.video.id,
      source,
      siteId: details.video.siteId,
    );
    if (_preCacheKey == key) {
      return;
    }
    final previous = _preCacheDataSource;
    if (previous != null) {
      try {
        await controller.stopPreCache(previous);
      } on Object {
        // 停止过时预缓存失败不应影响新的预缓存任务。
      }
    }
    if (!mounted || operation != _preCacheOperation) {
      return;
    }
    late final Map<String, String> headers;
    try {
      headers = await widget.api.mediaHeadersFor(details.video);
    } on Object {
      return;
    }
    if (!mounted || operation != _preCacheOperation) {
      return;
    }
    final preCacheSize = aggressive
        ? playlistVideoPreCacheSizeForNetwork(network)
        : videoPreCacheSizeForNetwork(network);
    final dataSource = PlayerDataSource.network(
      source.url,
      headers: headers,
      cacheConfiguration: CacheConfiguration(
        useCache: true,
        preCacheSize: preCacheSize,
        maxCacheSize: 1024 * 1024 * 1024,
        maxCacheFileSize: 512 * 1024 * 1024,
        key: key,
      ),
    );
    _preCacheDataSource = dataSource;
    _preCacheKey = key;
    try {
      await controller.preCache(dataSource);
    } on Object {
      // 预缓存失败不影响当前视频，正式切换时仍会重新加载。
    }
  }

  Future<void> _stopPreCache() async {
    _preCacheOperation += 1;
    final dataSource = _preCacheDataSource;
    _preCacheDataSource = null;
    _preCacheKey = null;
    final controller = _controller;
    if (dataSource == null || controller == null) {
      return;
    }
    try {
      await controller.stopPreCache(dataSource);
    } on Object {
      // 预缓存只是体验优化，取消失败不能阻断播放。
    }
  }

  void _bindVideoController() {
    final next = _controller;
    if (identical(next, _videoController)) {
      return;
    }
    _unbindVideoController();
    _videoController = next;
    _videoController?.addVideoListener(_onVideoValueChanged);
  }

  void _unbindVideoController() {
    _videoController?.removeVideoListener(_onVideoValueChanged);
    _videoController = null;
  }

  void _onBetterPlayerEvent(PlayerEvent event) {
    if (!mounted) {
      return;
    }
    switch (event.betterPlayerEventType) {
      case PlayerEventType.setupDataSource:
        widget.handle?._setCanCollapseDetails(false);
        _bindVideoController();
      case PlayerEventType.initialized:
        _bindVideoController();
      case PlayerEventType.play:
        _explicitlyPaused = false;
        widget.handle?._setPlaying(true);
        widget.handle?._setCanCollapseDetails(false);
        _updatePlaybackService(true);
      case PlayerEventType.pause:
        _explicitlyPaused = true;
        widget.handle?._setPlaying(false);
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(true);
        _updatePlaybackService(false);
      case PlayerEventType.bufferingStart:
        widget.handle?._setBuffering(true);
        if (!_explicitlyPaused) {
          widget.handle?._setCanCollapseDetails(false);
        }
      case PlayerEventType.bufferingEnd:
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(
          _explicitlyPaused && !(widget.handle?.isPlaying ?? false),
        );
      case PlayerEventType.exception:
        widget.handle?._setPlaying(false);
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(false);
        unawaited(_playbackService.setActive(false));
        unawaited(
          ref
              .read(appLogServiceProvider)
              .warning(
                '播放器报告异常：${mediaSourceDiagnostic(_selectedSource)}；'
                '${playerErrorDiagnostic(event.parameters?['exception'])}',
                component: 'video_player',
              ),
        );
        final value = _videoController?.playerValue;
        if (!_refreshingSource && value != null) {
          unawaited(
            _refreshSources(
              failedSource: _selectedSource,
              resumeAt: value.position,
              shouldPlay: _lastKnownPlaying,
            ),
          );
        }
      case PlayerEventType.finished:
        widget.handle?._setPlaying(false);
        widget.handle?._setBuffering(false);
        widget.handle?._setCanCollapseDetails(false);
        unawaited(_playbackService.setActive(false));
        if (!_finishedNotified) {
          _finishedNotified = true;
          widget.onFinished?.call();
        }
      case PlayerEventType.openFullscreen:
        _scrollToTopController.setSuppressed(true);
      case PlayerEventType.hideFullscreen:
        _scrollToTopController.setSuppressed(false);
      default:
        break;
    }
  }

  void _onVideoValueChanged() {
    final value = _videoController?.playerValue;
    if (value == null || !mounted) {
      return;
    }
    _lastKnownPlaying = value.isPlaying;
    widget.handle?._setPlaying(value.isPlaying);
    widget.handle?._setBuffering(_explicitlyPaused ? false : value.isBuffering);
    if (value.isPlaying || (value.isBuffering && !_explicitlyPaused)) {
      widget.handle?._setCanCollapseDetails(false);
    } else if (_explicitlyPaused) {
      widget.handle?._setCanCollapseDetails(true);
    }
    if (value.isPlaying && _recoverySource != null) {
      final source = _recoverySource!;
      final elapsed = _recoveryStopwatch?.elapsedMilliseconds ?? 0;
      _recoverySource = null;
      _recoveryStopwatch = null;
      unawaited(
        ref
            .read(appLogServiceProvider)
            .info(
              '播放器自动恢复成功；${mediaSourceDiagnostic(source)}；耗时=${elapsed}ms',
              component: 'video_player',
            ),
      );
    }
    if (value.isPlaying && !_historyCacheInvalidated) {
      _historyCacheInvalidated = true;
      widget.api.invalidateHistoryCache();
      unawaited(widget.api.reportWatchHistory(widget.video));
    }
    final keepAwake =
        ref.read(appSettingsRepositoryProvider).settings.keepScreenAwake &&
        value.isPlaying;
    if (keepAwake != _wakeLockEnabled) {
      unawaited(_updateWakeLock(keepAwake));
    }
    final second = value.position.inSeconds;
    if (!_switchingVideo &&
        !_seeking &&
        value.initialized &&
        second >= 0 &&
        (second - _lastSavedSecond).abs() >= 5) {
      _lastSavedSecond = second;
      unawaited(_persist(value));
    }
  }

  /// 后台播放开启且确实在播放时维持前台服务；否则立即停掉，避免空转耗电。
  void _updatePlaybackService(bool playing) {
    final enabled = ref
        .read(appSettingsRepositoryProvider)
        .settings
        .backgroundPlayback;
    unawaited(_playbackService.setActive(playing && enabled));
  }

  Future<void> _updateWakeLock(bool enabled) async {
    _wakeLockEnabled = enabled;
    try {
      await _wakeLock.setEnabled(enabled);
    } catch (_) {
      if (enabled) {
        _wakeLockEnabled = false;
      }
    }
  }

  Future<bool> _refreshSources({
    required VideoSource failedSource,
    required Duration resumeAt,
    required bool shouldPlay,
    bool force = false,
  }) async {
    if (!force && _automaticSourceRefreshes >= _maxAutomaticSourceRefreshes) {
      if (mounted) {
        setState(() {
          _initializing = false;
          _switchingVideo = false;
          _error = '视频地址已连续刷新多次仍无法播放，请稍后手动重试。';
        });
      }
      return false;
    }
    switch (sourceRefreshGate(
      refreshing: _refreshingSource,
      force: force,
      previouslyFailed: _failedUrls.contains(failedSource.url),
    )) {
      case SourceRefreshGate.waitForActiveRefresh:
        return false;
      case SourceRefreshGate.rejectFailedUrl:
        if (mounted) {
          setState(() {
            _initializing = false;
            _switchingVideo = false;
            _error = '此视频源仍不可用，请重试刷新视频地址。';
          });
        }
        return false;
      case SourceRefreshGate.proceed:
        break;
    }
    _failedUrls.add(failedSource.url);
    _automaticSourceRefreshes += 1;
    final recoveryStopwatch = Stopwatch()..start();
    unawaited(
      ref
          .read(appLogServiceProvider)
          .info(
            '播放器开始自动恢复；attempt=$_automaticSourceRefreshes；'
            '${mediaSourceDiagnostic(failedSource)}；resume=${resumeAt.inSeconds}s',
            component: 'video_player',
          ),
    );
    _refreshingSource = true;
    if (mounted) {
      setState(() {
        _initializing = true;
        _error = null;
      });
    }
    try {
      final details = await widget.api.refreshVideoDetails(widget.video);
      if (!mounted) {
        return false;
      }
      if (details.sources.isEmpty) {
        setState(() {
          _initializing = false;
          _switchingVideo = false;
          _error = '刷新后仍未找到可播放的视频源。';
        });
        return false;
      }
      _sources = List.of(details.sources);
      final nextSource = selectRecoveryVideoSource(
        _sources,
        failedSource: failedSource,
        failedUrls: force ? const {} : _failedUrls,
      );
      if (nextSource == null) {
        setState(() {
          _initializing = false;
          _switchingVideo = false;
          _error = '没有可用的备用清晰度，请稍后重试。';
        });
        unawaited(
          ref
              .read(appLogServiceProvider)
              .warning(
                '播放器自动恢复失败；reason=no-alternate-source；'
                'attempt=$_automaticSourceRefreshes；耗时=${recoveryStopwatch.elapsedMilliseconds}ms',
                component: 'video_player',
              ),
        );
        return false;
      }
      unawaited(
        ref
            .read(appLogServiceProvider)
            .info(
              '播放器自动恢复选择备用源；from=${failedSource.label}；'
              'to=${nextSource.label}；${mediaSourceDiagnostic(nextSource)}',
              component: 'video_player',
            ),
      );
      final loaded = await _setSource(
        nextSource,
        resumeAt: resumeAt,
        shouldPlay: shouldPlay,
        allowRefresh: false,
      );
      if (loaded) {
        _recoverySource = nextSource;
        _recoveryStopwatch = recoveryStopwatch;
      } else {
        unawaited(
          ref
              .read(appLogServiceProvider)
              .warning(
                '播放器自动恢复装载失败；${mediaSourceDiagnostic(nextSource)}；'
                '耗时=${recoveryStopwatch.elapsedMilliseconds}ms',
                component: 'video_player',
              ),
        );
      }
      return loaded;
    } catch (error) {
      if (mounted) {
        setState(() {
          _initializing = false;
          _switchingVideo = false;
          _error = '刷新视频地址失败：${friendlyErrorMessage(error)}';
        });
      }
      unawaited(
        ref
            .read(appLogServiceProvider)
            .warning(
              '播放器自动恢复异常；${playerErrorDiagnostic(error)}；'
              '耗时=${recoveryStopwatch.elapsedMilliseconds}ms',
              component: 'video_player',
            ),
      );
      return false;
    } finally {
      _refreshingSource = false;
    }
  }

  Future<void> _manualRetry() async {
    _failedUrls.clear();
    _automaticSourceRefreshes = 0;
    final value = _videoController?.playerValue;
    await _refreshSources(
      failedSource: _selectedSource,
      resumeAt: value?.position ?? Duration.zero,
      shouldPlay: _lastKnownPlaying,
      force: true,
    );
  }

  void _changeSource(VideoSource source) {
    if (!_initializing && source != _selectedSource) {
      unawaited(_setSource(source));
    }
  }

  Future<VerifiedSeekResult> _seekVerified(Duration target) async {
    final controller = _controller;
    final value = controller?.playerValue;
    if (controller == null || value == null) {
      return const VerifiedSeekResult(position: Duration.zero, matched: false);
    }
    _seeking = true;
    try {
      final result = await verifyPlayerSeek(
        target: target,
        seek: controller.seekTo,
        readActualPosition: () async => controller.playerValue?.position,
      );
      return result;
    } on Object {
      return VerifiedSeekResult(
        position: controller.playerValue?.position ?? value.position,
        matched: false,
      );
    } finally {
      _seeking = false;
    }
  }

  Future<void> _persist(VideoPlayerValue value) {
    return _persistForVideo(widget.video, value);
  }

  Future<void> _persistForVideo(VideoItem video, VideoPlayerValue value) {
    final duration = value.duration;
    if (!value.initialized || duration == null) {
      return Future.value();
    }
    return _playback.savePosition(
      video: video,
      position: value.position,
      duration: duration,
    );
  }

  @override
  Widget build(BuildContext context) {
    final translationService = ref.read(translationServiceProvider);
    return ListenableBuilder(
      listenable: translationService,
      builder: (context, _) {
        if (translationService.shouldAutoTranslateTitle(
          widget.video.id,
          widget.video.title,
          siteId: widget.video.siteId,
        )) {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            unawaited(
              translationService.requestAutomaticTitle(
                videoId: widget.video.id,
                raw: widget.video.title,
                videoSlug: widget.video.slug,
                siteId: widget.video.siteId,
              ),
            );
          });
        }
        final player = _buildPlayer(translationService);
        if (widget.embedded) return player;
        return Scaffold(
          appBar: AppBar(
            title: LocalizedTranslationText(
              value: translationService.resolveTitle(
                widget.video.id,
                widget.video.title,
                siteId: widget.video.siteId,
              ),
              maxLines: 2,
            ),
          ),
          body: Center(child: player),
        );
      },
    );
  }

  Widget _buildPlayer(TranslationService translationService) {
    return AspectRatio(
      key: const ValueKey('inline-video-player'),
      aspectRatio: 16 / 9,
      child: ColoredBox(
        color: Colors.black,
        child: Stack(
          fit: StackFit.expand,
          children: [
            if (_controller != null)
              BetterPlayer(controller: _controller!)
            else
              const SizedBox.shrink(),
            if (!_hasPreparedSource && widget.video.thumbnailUrl != null)
              CachedNetworkImage(
                imageUrl: widget.video.thumbnailUrl!,
                httpHeaders: widget.video.site.mediaHeaders(),
                fit: BoxFit.cover,
                errorWidget: (context, _, _) => const SizedBox.shrink(),
              ),
            if (_initializing && !_switchingVideo)
              ColoredBox(
                color: Colors.black54,
                child: Center(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const CircularProgressIndicator(color: Colors.white),
                      if (_refreshingSource) ...[
                        const SizedBox(height: 12),
                        const AppText(
                          '正在刷新视频地址…',
                          style: TextStyle(color: Colors.white),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
            if (_error != null)
              _PlayerError(message: _error!, onRetry: _manualRetry),
          ],
        ),
      ),
    );
  }
}

class _FluleVideoControls extends StatefulWidget {
  const _FluleVideoControls({
    required this.controller,
    required this.title,
    required this.sources,
    required this.selectedSource,
    required this.onSourceChanged,
    required this.onSeek,
    required this.onVisibilityChanged,
    required this.mediaVolume,
    required this.showBackButton,
  });

  final BetterPlayerController controller;
  final String title;
  final List<VideoSource> sources;
  final VideoSource selectedSource;
  final ValueChanged<VideoSource> onSourceChanged;
  final Future<VerifiedSeekResult> Function(Duration target) onSeek;
  final ValueChanged<bool> onVisibilityChanged;
  final MediaVolumeService mediaVolume;
  final bool showBackButton;

  @override
  State<_FluleVideoControls> createState() => _FluleVideoControlsState();
}

class _FluleVideoControlsState extends State<_FluleVideoControls>
    with SingleTickerProviderStateMixin {
  static const _speeds = [0.5, 1.0, 1.25, 1.5, 2.0];
  BetterPlayerController? _videoController;
  Timer? _hideTimer;
  Timer? _lockTimer;
  Timer? _gestureFeedbackTimer;
  late final AnimationController _speedIndicatorController;
  late bool _visible;
  late bool _useFullscreenLayout;
  var _animateOpacity = true;
  Duration? _dragPosition;
  List<({Duration start, Duration end})> _stableBuffered = const [];
  var _locked = false;
  var _lockVisible = false;
  Offset? _panStart;
  Duration? _panPosition;
  double _panVolume = 1;
  PlayerGestureAxis? _gestureAxis;
  Duration? _gestureTargetPosition;
  String? _gestureFeedback;
  bool _buffering = false;
  bool _temporarySpeedActive = false;
  double? _speedBeforeTemporaryBoost;
  Future<void>? _temporarySpeedSetFuture;

  @override
  void initState() {
    super.initState();
    _visible = initialVideoControlsVisible(widget.controller.isFullScreen);
    _useFullscreenLayout = widget.controller.isFullScreen;
    _speedIndicatorController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1050),
    );
    widget.controller.addEventsListener(_onPlayerEvent);
    _bindVideoController();
    unawaited(
      widget.mediaVolume.current().then((volume) {
        if (volume != null) {
          _panVolume = volume;
        }
      }),
    );
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) {
        return;
      }
      widget.onVisibilityChanged(_visible);
      if (_visible) {
        _scheduleHide();
      }
    });
  }

  @override
  void didUpdateWidget(covariant _FluleVideoControls oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.controller != widget.controller) {
      oldWidget.controller.removeEventsListener(_onPlayerEvent);
      widget.controller.addEventsListener(_onPlayerEvent);
      _stableBuffered = const [];
      _useFullscreenLayout = widget.controller.isFullScreen;
      _bindVideoController();
    } else if (oldWidget.selectedSource.url != widget.selectedSource.url) {
      _stableBuffered = const [];
    }
  }

  @override
  void dispose() {
    _hideTimer?.cancel();
    _lockTimer?.cancel();
    _gestureFeedbackTimer?.cancel();
    _speedIndicatorController.dispose();
    if (_temporarySpeedActive && _speedBeforeTemporaryBoost != null) {
      unawaited(widget.controller.setSpeed(_speedBeforeTemporaryBoost!));
    }
    widget.controller.removeEventsListener(_onPlayerEvent);
    _videoController?.removeVideoListener(_onValueChanged);
    super.dispose();
  }

  void _onPlayerEvent(PlayerEvent event) {
    if (!mounted) {
      return;
    }
    switch (event.betterPlayerEventType) {
      case PlayerEventType.initialized:
      case PlayerEventType.changedResolution:
        _bindVideoController();
        setState(() {});
      case PlayerEventType.openFullscreen:
        _hideTimer?.cancel();
        _bindVideoController();
        setState(() {
          _visible = videoControlsVisibleAfterFullscreenEvent(
            event.betterPlayerEventType,
            _visible,
          );
          _useFullscreenLayout = videoControlsUseFullscreenLayoutAfterEvent(
            event.betterPlayerEventType,
            _useFullscreenLayout,
          );
          _animateOpacity = videoControlsAnimateOpacityAfterEvent(
            event.betterPlayerEventType,
          );
        });
        widget.onVisibilityChanged(false);
      case PlayerEventType.hideFullscreen:
        _bindVideoController();
        setState(() {
          _locked = false;
          _lockVisible = false;
          _visible = videoControlsVisibleAfterFullscreenEvent(
            event.betterPlayerEventType,
            _visible,
          );
          _useFullscreenLayout = videoControlsUseFullscreenLayoutAfterEvent(
            event.betterPlayerEventType,
            _useFullscreenLayout,
          );
          _animateOpacity = videoControlsAnimateOpacityAfterEvent(
            event.betterPlayerEventType,
          );
        });
        _lockTimer?.cancel();
        widget.onVisibilityChanged(true);
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (mounted) {
            _scheduleHide();
          }
        });
      case PlayerEventType.setupDataSource:
        _stableBuffered = const [];
        _bindVideoController();
        setState(() {});
      default:
        break;
    }
  }

  void _bindVideoController() {
    final next = widget.controller;
    if (identical(next, _videoController)) {
      return;
    }
    _videoController?.removeVideoListener(_onValueChanged);
    _videoController = next;
    _videoController?.addVideoListener(_onValueChanged);
  }

  void _onValueChanged() {
    if (!mounted) {
      return;
    }
    final value = _videoController?.playerValue;
    final buffered = value?.buffered ?? const [];
    if (buffered.isNotEmpty) {
      _stableBuffered = mergeBufferedRanges(
        _stableBuffered,
        buffered
            .map((range) => (start: range.start, end: range.end))
            .toList(growable: false),
      );
    }
    final buffering = playerShouldShowBufferingIndicator(
      initialized: value?.initialized == true,
      isPlaying: value?.isPlaying == true,
      isBuffering: value?.isBuffering == true,
    );
    final bufferingChanged = buffering != _buffering;
    var visibilityChanged = false;
    if (bufferingChanged) {
      _buffering = buffering;
      if (buffering && !_locked && !_visible) {
        _visible = true;
        visibilityChanged = true;
      }
    }
    if (!playerControlsShouldRebuild(
      visible: _visible,
      bufferingChanged: bufferingChanged,
    )) {
      return;
    }
    setState(() {});
    if (visibilityChanged) {
      widget.onVisibilityChanged(true);
    }
    if (buffering) {
      _hideTimer?.cancel();
    } else if (bufferingChanged && _visible && !_locked) {
      _scheduleHide();
    }
  }

  void _toggleControls() {
    _hideTimer?.cancel();
    setState(() => _visible = !_visible);
    widget.onVisibilityChanged(_visible);
    if (_visible) {
      _scheduleHide();
    }
  }

  void _showControls() {
    if (!_visible) {
      setState(() => _visible = true);
      widget.onVisibilityChanged(true);
    }
    _scheduleHide();
  }

  void _scheduleHide() {
    _hideTimer?.cancel();
    if (_locked || !_visible || _buffering || _temporarySpeedActive) {
      return;
    }
    _hideTimer = Timer(const Duration(seconds: 3), () {
      if (mounted &&
          _visible &&
          !_locked &&
          !_buffering &&
          !_temporarySpeedActive) {
        setState(() => _visible = false);
        widget.onVisibilityChanged(false);
      }
    });
  }

  Future<void> _togglePlayback() async {
    if (_videoController?.playerValue?.isPlaying == true) {
      await widget.controller.pause();
    } else {
      await widget.controller.play();
    }
    _showControls();
  }

  void _showGestureFeedback(String value) {
    _gestureFeedbackTimer?.cancel();
    setState(() => _gestureFeedback = value);
    _gestureFeedbackTimer = Timer(const Duration(milliseconds: 650), () {
      if (mounted) {
        setState(() => _gestureFeedback = null);
      }
    });
  }

  Future<void> _togglePlaybackFromGesture() async {
    if (_videoController?.playerValue?.isPlaying == true) {
      await widget.controller.pause();
      _hideTimer?.cancel();
    } else {
      await widget.controller.play();
    }
    _hideTimer?.cancel();
    if (_visible) {
      setState(() => _visible = false);
      widget.onVisibilityChanged(false);
    }
    _showGestureFeedback(
      _videoController?.playerValue?.isPlaying == true ? '播放' : '暂停',
    );
  }

  Future<void> _startTemporarySpeedBoost() async {
    final value = _videoController?.playerValue;
    if (_locked ||
        _temporarySpeedActive ||
        value == null ||
        !value.initialized ||
        !value.isPlaying) {
      return;
    }
    _hideTimer?.cancel();
    _speedBeforeTemporaryBoost = value.speed;
    setState(() {
      _temporarySpeedActive = true;
      _visible = false;
      _panStart = null;
      _panPosition = null;
      _gestureTargetPosition = null;
      _gestureAxis = null;
      _dragPosition = null;
      _gestureFeedback = null;
    });
    widget.onVisibilityChanged(false);
    _speedIndicatorController.repeat();
    final future = widget.controller.setSpeed(2.0);
    _temporarySpeedSetFuture = future;
    try {
      await future;
    } on Object {
      if (mounted && _temporarySpeedActive) {
        await _stopTemporarySpeedBoost();
      }
    }
  }

  Future<void> _stopTemporarySpeedBoost() async {
    if (!_temporarySpeedActive) return;
    final restoreSpeed = _speedBeforeTemporaryBoost ?? 1.0;
    final pending = _temporarySpeedSetFuture;
    setState(() {
      _temporarySpeedActive = false;
      _speedBeforeTemporaryBoost = null;
      _temporarySpeedSetFuture = null;
    });
    _speedIndicatorController
      ..stop()
      ..value = 0;
    if (pending != null) {
      try {
        await pending;
      } on Object {
        // 临时倍速设置失败时仍继续尝试恢复原速度。
      }
    }
    try {
      await widget.controller.setSpeed(restoreSpeed);
    } on Object {
      // 播放器切换视频或退出页面时，恢复失败无需阻断界面。
    }
    if (mounted && !_locked && !_buffering) {
      _scheduleHide();
    }
  }

  double _speedArrowOpacity(int index) {
    return playerSpeedIndicatorOpacity(_speedIndicatorController.value, index);
  }

  void _showLockButton() {
    if (!_locked) {
      return;
    }
    _lockTimer?.cancel();
    setState(() => _lockVisible = true);
    _lockTimer = Timer(const Duration(seconds: 3), () {
      if (mounted && _locked) {
        setState(() => _lockVisible = false);
      }
    });
  }

  void _toggleLock() {
    _hideTimer?.cancel();
    _lockTimer?.cancel();
    if (_locked) {
      setState(() {
        _locked = false;
        _lockVisible = false;
      });
      _showControls();
      return;
    }
    setState(() {
      _locked = true;
      _lockVisible = true;
      _visible = false;
    });
    widget.onVisibilityChanged(false);
    _showLockButton();
  }

  void _onPanStart(DragStartDetails details) {
    if (_locked || _temporarySpeedActive) {
      return;
    }
    final value = _videoController?.playerValue;
    if (value?.duration == null) {
      return;
    }
    _hideTimer?.cancel();
    setState(() {
      _panStart = details.localPosition;
      _panPosition = value!.position;
      _gestureTargetPosition = null;
      _gestureAxis = null;
    });
    unawaited(
      widget.mediaVolume.current().then((volume) {
        if (mounted && _panStart != null && volume != null) {
          _panVolume = volume;
        }
      }),
    );
  }

  void _onPanUpdate(DragUpdateDetails details) {
    final start = _panStart;
    final value = _videoController?.playerValue;
    final duration = value?.duration;
    if (start == null ||
        value == null ||
        duration == null ||
        _locked ||
        _temporarySpeedActive) {
      return;
    }
    final delta = details.localPosition - start;
    final axis = _gestureAxis ?? playerGestureAxisForDelta(delta);
    if (axis == null) {
      return;
    }
    _gestureAxis = axis;
    final size = context.size ?? MediaQuery.sizeOf(context);
    if (axis == PlayerGestureAxis.horizontal) {
      final target = playerGestureTargetPosition(
        initial: _panPosition ?? value.position,
        duration: duration,
        deltaX: delta.dx,
        width: size.width,
      );
      setState(() {
        _gestureTargetPosition = target;
        _dragPosition = target;
        _gestureFeedback = '${_time(target)} / ${_time(duration)}';
        _visible = true;
      });
      widget.onVisibilityChanged(true);
      return;
    }
    final target = playerGestureTargetVolume(
      initial: _panVolume,
      deltaY: delta.dy,
      height: size.height,
    );
    setState(() => _gestureFeedback = '音量 ${(target * 100).round()}%');
    unawaited(widget.mediaVolume.setNormalized(target));
  }

  void _onPanEnd(DragEndDetails details) {
    if (_temporarySpeedActive) return;
    final target = _gestureTargetPosition;
    final axis = _gestureAxis;
    setState(() {
      _panStart = null;
      _panPosition = null;
      _gestureTargetPosition = null;
      _gestureAxis = null;
      if (axis != PlayerGestureAxis.horizontal) {
        _dragPosition = null;
      }
    });
    if (axis == PlayerGestureAxis.horizontal && target != null) {
      unawaited(_commitPanSeek(target));
    }
    if (_gestureFeedback != null) {
      _showGestureFeedback(_gestureFeedback!);
    }
    if (!_locked) {
      _scheduleHide();
    }
  }

  Future<void> _commitPanSeek(Duration target) async {
    try {
      await widget.onSeek(target);
    } on Object {
      // 手势 seek 失败时恢复控件状态，播放器本身继续保持原位置。
    } finally {
      if (mounted && _dragPosition == target) {
        setState(() => _dragPosition = null);
      }
    }
  }

  Future<void> _seekFromProgressBar(Duration target) async {
    _hideTimer?.cancel();
    if (mounted) {
      setState(() {
        _dragPosition = target;
        _visible = true;
      });
      widget.onVisibilityChanged(true);
    }
    try {
      await widget.onSeek(target);
    } on Object {
      // 进度条 seek 失败时清理拖动状态，避免未捕获异步异常。
    } finally {
      if (mounted && _dragPosition == target) {
        setState(() => _dragPosition = null);
        _scheduleHide();
      }
    }
  }

  void _onPanCancel() {
    if (_temporarySpeedActive) return;
    if (!mounted) {
      return;
    }
    setState(() {
      _panStart = null;
      _panPosition = null;
      _gestureTargetPosition = null;
      _gestureAxis = null;
      _dragPosition = null;
      _gestureFeedback = null;
    });
    _scheduleHide();
  }

  @override
  Widget build(BuildContext context) {
    final value = _videoController?.playerValue;
    return GestureDetector(
      key: const ValueKey('video-controls-pan-area'),
      behavior: HitTestBehavior.opaque,
      dragStartBehavior: DragStartBehavior.down,
      onPanStart: _locked || _temporarySpeedActive ? null : _onPanStart,
      onPanUpdate: _locked || _temporarySpeedActive ? null : _onPanUpdate,
      onPanEnd: _locked || _temporarySpeedActive ? null : _onPanEnd,
      onPanCancel: _locked || _temporarySpeedActive ? null : _onPanCancel,
      child: Stack(
        fit: StackFit.expand,
        children: [
          GestureDetector(
            key: const ValueKey('video-controls-tap-area'),
            behavior: HitTestBehavior.opaque,
            onTap: _locked ? _showLockButton : _toggleControls,
            onDoubleTap: _locked
                ? _showLockButton
                : () => unawaited(_togglePlaybackFromGesture()),
            // Flutter 的长按识别阈值为 500ms；识别成功后会赢得手势竞技场，
            // 后续移动不会再转为横向快进或纵向音量手势。
            onLongPressStart: _locked
                ? null
                : (_) => unawaited(_startTemporarySpeedBoost()),
            onLongPressEnd: _locked
                ? null
                : (_) => unawaited(_stopTemporarySpeedBoost()),
            onLongPressCancel: _locked
                ? null
                : () => unawaited(_stopTemporarySpeedBoost()),
          ),
          IgnorePointer(
            ignoring: !_visible || _locked,
            child: AnimatedOpacity(
              key: const ValueKey('video-controls-opacity'),
              opacity: _visible ? 1 : 0,
              duration: _animateOpacity
                  ? const Duration(milliseconds: 160)
                  : Duration.zero,
              child: Stack(
                fit: StackFit.expand,
                children: [
                  if (_useFullscreenLayout)
                    Align(
                      alignment: Alignment.topCenter,
                      child: _buildTopRow(context),
                    ),
                  if (widget.showBackButton && !_useFullscreenLayout)
                    Align(
                      alignment: Alignment.topLeft,
                      child: SafeArea(
                        bottom: false,
                        minimum: const EdgeInsets.only(left: 6, top: 4),
                        child: IconButton(
                          tooltip: context.uiText('返回'),
                          onPressed: () => Navigator.of(context).maybePop(),
                          icon: const Icon(
                            Icons.arrow_back,
                            color: Colors.white,
                            shadows: [
                              Shadow(color: Colors.black, blurRadius: 6),
                            ],
                          ),
                        ),
                      ),
                    ),
                  Align(
                    alignment: Alignment.bottomCenter,
                    child: value == null || !value.initialized
                        ? const SizedBox.shrink()
                        : _buildControlRow(context, value),
                  ),
                ],
              ),
            ),
          ),
          if (_useFullscreenLayout && (_visible || _lockVisible))
            Align(
              alignment: Alignment.centerLeft,
              child: SafeArea(
                child: IconButton.filledTonal(
                  tooltip: context.uiText(_locked ? '解锁控件' : '锁定控件'),
                  onPressed: _toggleLock,
                  icon: Icon(_locked ? Icons.lock : Icons.lock_open),
                ),
              ),
            ),
          if (_gestureFeedback != null)
            IgnorePointer(
              child: Center(
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: Colors.black54,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 16,
                      vertical: 10,
                    ),
                    child: Text(
                      _gestureFeedback!,
                      style: const TextStyle(color: Colors.white),
                    ),
                  ),
                ),
              ),
            ),
          if (_buffering)
            const IgnorePointer(
              child: Center(
                child: SizedBox.square(
                  dimension: 34,
                  child: CircularProgressIndicator(
                    strokeWidth: 3,
                    color: Colors.white,
                    backgroundColor: Colors.black26,
                  ),
                ),
              ),
            ),
          if (_temporarySpeedActive)
            IgnorePointer(
              child: Align(
                alignment: const Alignment(0, -0.28),
                child: AnimatedBuilder(
                  animation: _speedIndicatorController,
                  builder: (context, _) => Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      for (var index = 0; index < 3; index++)
                        Icon(
                          Icons.play_arrow_rounded,
                          size: 19,
                          color: Colors.white.withValues(
                            alpha: _speedArrowOpacity(index),
                          ),
                          shadows: const [
                            Shadow(color: Colors.black45, blurRadius: 4),
                          ],
                        ),
                    ],
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _buildTopRow(BuildContext context) {
    return SafeArea(
      bottom: false,
      minimum: const EdgeInsets.symmetric(horizontal: 8),
      child: SizedBox(
        height: 52,
        child: Row(
          children: [
            IconButton(
              tooltip: context.uiText('退出全屏'),
              onPressed: () => unawaited(_exitFullScreen()),
              icon: const Icon(
                Icons.arrow_back,
                color: Colors.white,
                shadows: [Shadow(color: Colors.black, blurRadius: 6)],
              ),
            ),
            const SizedBox(width: 4),
            Expanded(
              child: Text(
                widget.title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: Theme.of(context).textTheme.titleMedium?.copyWith(
                  color: Colors.white,
                  shadows: const [Shadow(color: Colors.black, blurRadius: 6)],
                ),
              ),
            ),
            const SizedBox(width: 12),
          ],
        ),
      ),
    );
  }

  Widget _buildControlRow(BuildContext context, VideoPlayerValue value) {
    final duration = value.duration ?? Duration.zero;
    final position = _dragPosition ?? value.position;
    final foreground = Colors.white;
    final textStyle = Theme.of(context).textTheme.labelSmall?.copyWith(
      color: foreground,
      fontSize: 10,
      height: 1,
      shadows: const [Shadow(color: Colors.black, blurRadius: 4)],
    );
    final isFullScreen = _useFullscreenLayout;
    final horizontalInset = isFullScreen ? 18.0 : 6.0;
    return SafeArea(
      top: false,
      bottom: isFullScreen,
      minimum: EdgeInsets.fromLTRB(horizontalInset, 0, horizontalInset, 3),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Padding(
            padding: const EdgeInsets.only(left: 2, bottom: 1),
            child: Text(
              key: const ValueKey('player-time-label'),
              '${_time(position)} / ${_time(duration)}',
              maxLines: 1,
              overflow: TextOverflow.clip,
              textAlign: TextAlign.left,
              style: textStyle,
            ),
          ),
          SizedBox(
            key: const ValueKey('player-control-row'),
            height: 36,
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                _CompactIconButton(
                  tooltip: context.uiText(value.isPlaying ? '暂停' : '播放'),
                  onPressed: _togglePlayback,
                  icon: value.isPlaying ? Icons.pause : Icons.play_arrow,
                ),
                const SizedBox(width: 2),
                Expanded(
                  child: _VideoProgressBar(
                    value: value,
                    dragPosition: _dragPosition,
                    buffered: _stableBuffered,
                    onSeek: (position) =>
                        unawaited(_seekFromProgressBar(position)),
                  ),
                ),
                const SizedBox(width: 2),
                _CompactPopup<VideoSource>(
                  tooltip: context.uiText('清晰度'),
                  label: widget.selectedSource.label,
                  values: widget.sources,
                  selected: widget.selectedSource,
                  labelFor: (source) => source.label,
                  onSelected: widget.onSourceChanged,
                  onInteraction: _showControls,
                ),
                _CompactPopup<double>(
                  tooltip: context.uiText('播放速度'),
                  label: '${value.speed}x',
                  values: _speeds,
                  selected: value.speed,
                  labelFor: (speed) => '${speed}x',
                  onSelected: (speed) =>
                      unawaited(widget.controller.setSpeed(speed)),
                  onInteraction: _showControls,
                ),
                if (!isFullScreen)
                  _CompactIconButton(
                    tooltip: context.uiText('全屏'),
                    onPressed: _enterFullScreen,
                    icon: Icons.fullscreen,
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  void _enterFullScreen() {
    _hideTimer?.cancel();
    setState(() {
      _visible = false;
      _animateOpacity = false;
    });
    widget.onVisibilityChanged(false);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && !widget.controller.isFullScreen) {
        widget.controller.enterFullScreen();
      }
    });
  }

  Future<void> _exitFullScreen() async {
    final navigator = Navigator.of(context, rootNavigator: true);
    final popped = await navigator.maybePop();
    if (!popped && widget.controller.isFullScreen) {
      widget.controller.exitFullScreen();
    }
  }
}

class _CompactIconButton extends StatelessWidget {
  const _CompactIconButton({
    required this.tooltip,
    required this.onPressed,
    required this.icon,
  });

  final String tooltip;
  final VoidCallback onPressed;
  final IconData icon;

  @override
  Widget build(BuildContext context) {
    return IconButton(
      tooltip: tooltip,
      onPressed: onPressed,
      padding: EdgeInsets.zero,
      constraints: const BoxConstraints.tightFor(width: 38, height: 36),
      visualDensity: VisualDensity.compact,
      style: IconButton.styleFrom(
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
      ),
      icon: Icon(
        icon,
        color: Colors.white,
        size: 24,
        shadows: const [Shadow(color: Colors.black, blurRadius: 5)],
      ),
    );
  }
}

class _CompactPopup<T> extends StatelessWidget {
  const _CompactPopup({
    required this.tooltip,
    required this.label,
    required this.values,
    required this.selected,
    required this.labelFor,
    required this.onSelected,
    required this.onInteraction,
  });

  final String tooltip;
  final String label;
  final List<T> values;
  final T selected;
  final String Function(T value) labelFor;
  final ValueChanged<T> onSelected;
  final VoidCallback onInteraction;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return PopupMenuButton<T>(
      requestFocus: false,
      tooltip: tooltip,
      initialValue: selected,
      onOpened: () {
        dismissInputFocus();
        onInteraction();
      },
      onCanceled: onInteraction,
      onSelected: (value) {
        onSelected(value);
        onInteraction();
      },
      color: colors.surfaceContainerHigh,
      constraints: const BoxConstraints(minWidth: 92, maxWidth: 150),
      itemBuilder: (context) => values
          .map(
            (value) => PopupMenuItem<T>(
              value: value,
              height: 42,
              child: Row(
                children: [
                  SizedBox(
                    width: 22,
                    child: value == selected
                        ? Icon(Icons.check, size: 17, color: colors.onSurface)
                        : null,
                  ),
                  Text(
                    labelFor(value),
                    style: TextStyle(color: colors.onSurface),
                  ),
                ],
              ),
            ),
          )
          .toList(growable: false),
      child: ConstrainedBox(
        constraints: const BoxConstraints(minWidth: 42, minHeight: 36),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 4),
          child: Center(
            child: Text(
              label,
              maxLines: 1,
              style: const TextStyle(
                color: Colors.white,
                fontSize: 12,
                fontWeight: FontWeight.w600,
                shadows: [Shadow(color: Colors.black, blurRadius: 5)],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _VideoProgressBar extends StatefulWidget {
  const _VideoProgressBar({
    required this.value,
    required this.dragPosition,
    required this.buffered,
    required this.onSeek,
  });

  final VideoPlayerValue value;
  final Duration? dragPosition;
  final List<({Duration start, Duration end})> buffered;
  final ValueChanged<Duration> onSeek;

  @override
  State<_VideoProgressBar> createState() => _VideoProgressBarState();
}

class _VideoProgressBarState extends State<_VideoProgressBar> {
  Duration _positionFor(double dx, double width) {
    final duration = widget.value.duration ?? Duration.zero;
    if (width <= 0 || duration <= Duration.zero) {
      return Duration.zero;
    }
    return Duration(
      milliseconds: (duration.inMilliseconds * (dx / width).clamp(0.0, 1.0))
          .round(),
    );
  }

  @override
  Widget build(BuildContext context) {
    return LayoutBuilder(
      builder: (context, constraints) => GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTapUp: (details) => widget.onSeek(
          _positionFor(details.localPosition.dx, constraints.maxWidth),
        ),
        child: CustomPaint(
          painter: _ProgressPainter(
            duration: widget.value.duration ?? Duration.zero,
            position: widget.dragPosition ?? widget.value.position,
            buffered: widget.buffered,
            playedColor: Theme.of(context).colorScheme.primary,
            active: widget.dragPosition != null,
          ),
          child: const SizedBox(height: 28),
        ),
      ),
    );
  }
}

List<({Duration start, Duration end})> mergeBufferedRanges(
  List<({Duration start, Duration end})> previous,
  List<({Duration start, Duration end})> current,
) {
  final ranges = [...previous, ...current]
    ..removeWhere((range) => range.end <= range.start)
    ..sort((left, right) => left.start.compareTo(right.start));
  if (ranges.isEmpty) {
    return const [];
  }
  final merged = <({Duration start, Duration end})>[];
  for (final range in ranges) {
    if (merged.isEmpty || range.start > merged.last.end) {
      merged.add(range);
      continue;
    }
    final last = merged.removeLast();
    merged.add((
      start: last.start,
      end: range.end > last.end ? range.end : last.end,
    ));
  }
  return List.unmodifiable(merged);
}

class _ProgressPainter extends CustomPainter {
  const _ProgressPainter({
    required this.duration,
    required this.position,
    required this.buffered,
    required this.playedColor,
    required this.active,
  });

  final Duration duration;
  final Duration position;
  final List<({Duration start, Duration end})> buffered;
  final Color playedColor;
  final bool active;

  @override
  void paint(Canvas canvas, Size size) {
    final centerY = size.height / 2;
    final strokeWidth = playerProgressStrokeWidth(active);
    final background = Paint()
      ..color = Colors.white30
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round;
    final cached = Paint()
      ..color = Colors.white60
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round;
    final played = Paint()
      ..color = playedColor
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round;
    canvas.drawLine(
      Offset(0, centerY),
      Offset(size.width, centerY),
      background,
    );
    if (duration > Duration.zero) {
      for (final range in buffered) {
        final start = range.start.inMilliseconds / duration.inMilliseconds;
        final end = range.end.inMilliseconds / duration.inMilliseconds;
        canvas.drawLine(
          Offset(size.width * start.clamp(0.0, 1.0), centerY),
          Offset(size.width * end.clamp(0.0, 1.0), centerY),
          cached,
        );
      }
      final fraction = (position.inMilliseconds / duration.inMilliseconds)
          .clamp(0.0, 1.0);
      final x = size.width * fraction;
      canvas.drawLine(Offset(0, centerY), Offset(x, centerY), played);
      canvas.drawCircle(
        Offset(x, centerY),
        active ? 6.5 : 5,
        Paint()..color = playedColor,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _ProgressPainter oldDelegate) {
    return oldDelegate.duration != duration ||
        oldDelegate.position != position ||
        oldDelegate.buffered != buffered ||
        oldDelegate.playedColor != playedColor ||
        oldDelegate.active != active;
  }
}

class _PlayerError extends StatelessWidget {
  const _PlayerError({required this.message, required this.onRetry});

  final String message;
  final VoidCallback onRetry;

  @override
  Widget build(BuildContext context) {
    return ColoredBox(
      color: Colors.black,
      child: Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(Icons.error_outline, color: Colors.white70, size: 40),
              const SizedBox(height: 12),
              AppText(
                message,
                textAlign: TextAlign.center,
                style: const TextStyle(color: Colors.white),
              ),
              const SizedBox(height: 16),
              FilledButton.tonal(
                onPressed: onRetry,
                child: const AppText('重试'),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

String _time(Duration value) {
  final hours = value.inHours;
  final minutes = value.inMinutes.remainder(60).toString().padLeft(2, '0');
  final seconds = value.inSeconds.remainder(60).toString().padLeft(2, '0');
  return hours > 0 ? '$hours:$minutes:$seconds' : '$minutes:$seconds';
}
