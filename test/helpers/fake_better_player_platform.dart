import 'dart:async';

import 'package:better_player/better_player.dart';
import 'package:material_ui/material_ui.dart';

/// 全局共享的假平台实例，测试可以直接读取播放/暂停次数。
FakeBetterPlayerPlatform? fakeBetterPlayerPlatform;

/// 安装 better_player 的假平台实现。
///
/// better_player 1.33 拆成联邦插件后，测试环境没有注册平台实现，
/// [BetterPlayerPlatform] 的占位实现会在创建播放器时抛
/// UnimplementedError。所有 widget 测试都在
/// test/flutter_test_config.dart 里调用本函数，避免每个用例重复注册。
void installFakeBetterPlayerPlatform() {
  final platform = FakeBetterPlayerPlatform();
  fakeBetterPlayerPlatform = platform;
  BetterPlayerPlatform.instance = platform;
}

/// 内存版 [BetterPlayerPlatform]，只实现播放器页面用到的能力。
class FakeBetterPlayerPlatform extends BetterPlayerPlatform {
  static const String _key = 'fake-better-player';

  final StreamController<VideoEvent> _events =
      StreamController<VideoEvent>.broadcast();

  Duration position = Duration.zero;
  Duration duration = const Duration(minutes: 2);
  Size size = const Size(1280, 720);
  double volume = 1;
  double speed = 1;
  bool looping = false;
  bool disposed = false;
  int playCount = 0;
  int pauseCount = 0;
  final List<DataSource> dataSources = <DataSource>[];

  @override
  Future<int?> create({BufferingConfiguration? bufferingConfiguration}) async {
    return 1;
  }

  @override
  Future<void> setDataSource(int? textureId, DataSource dataSource) async {
    dataSources.add(dataSource);
    Timer.run(() {
      if (_events.isClosed) {
        return;
      }
      _events.add(
        VideoEvent(
          eventType: VideoEventType.initialized,
          key: _key,
          duration: duration,
          size: size,
        ),
      );
    });
  }

  @override
  Stream<VideoEvent> videoEventsFor(int? textureId) => _events.stream;

  @override
  Widget buildView(int? textureId) => const ColoredBox(color: Colors.black);

  @override
  Future<void> play(int? textureId) async {
    playCount += 1;
    _emit(VideoEventType.play);
  }

  @override
  Future<void> pause(int? textureId) async {
    pauseCount += 1;
    _emit(VideoEventType.pause);
  }

  @override
  Future<void> seekTo(int? textureId, Duration? value) async {
    position = value ?? Duration.zero;
    _emit(VideoEventType.seek, position: position);
  }

  @override
  Future<Duration> getPosition(int? textureId) async => position;

  @override
  Future<DateTime?> getAbsolutePosition(int? textureId) async => null;

  @override
  Future<void> setVolume(int? textureId, double volume) async {
    this.volume = volume;
  }

  @override
  Future<void> setSpeed(int? textureId, double speed) async {
    this.speed = speed;
  }

  @override
  Future<void> setLooping(int? textureId, bool looping) async {
    this.looping = looping;
  }

  @override
  Future<void> setMixWithOthers(int? textureId, bool mixWithOthers) async {}

  @override
  Future<void> setTrackParameters(
    int? textureId,
    int? width,
    int? height,
    int? bitrate,
  ) async {}

  @override
  Future<void> setAudioTrack(int? textureId, String? name, int? index) async {}

  @override
  Future<void> setTextTrack(int? textureId, String? name, int? index) async {}

  @override
  Future<bool?> isPictureInPictureSupported(int? textureId) async => false;

  @override
  Future<void> enablePictureInPicture(
    int? textureId,
    double? x,
    double? y,
    double? width,
    double? height,
  ) async {}

  @override
  Future<void> disablePictureInPicture(int? textureId) async {}

  @override
  Future<void> preCache(
    DataSource dataSource,
    int preCacheSize, {
    void Function(PreCacheProgress progress)? onProgress,
  }) async {}

  @override
  Future<void> stopPreCache(String url, String? cacheKey) async {}

  @override
  Future<void> clearCache() async {}

  @override
  Future<void> dispose(int? textureId) async {
    disposed = true;
  }

  void emitBufferingStart() => _emit(VideoEventType.bufferingStart);

  void emitBufferingEnd() => _emit(VideoEventType.bufferingEnd);

  void emitCompleted() => _emit(VideoEventType.completed);

  void emitSystemPlayback({required bool playing}) =>
      _emit(playing ? VideoEventType.play : VideoEventType.pause);

  void _emit(VideoEventType type, {Duration? position}) {
    if (_events.isClosed) {
      return;
    }
    _events.add(
      VideoEvent(
        eventType: type,
        key: _key,
        position: position ?? this.position,
      ),
    );
  }
}
