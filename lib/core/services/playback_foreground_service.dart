import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// 后台播放期间维持 Android 前台服务。
///
/// better_player 1.33 只用 media3 的 PlayerNotificationManager 发媒体通知，不再提供
/// 旧 vendored 包里的前台服务；缺少前台服务时 Doze 会掐断 HLS / 长连接，进程也更容易被回收。
abstract interface class PlaybackForegroundService {
  Future<void> start({String? title});

  Future<void> stop();
}

final class PlatformPlaybackForegroundService
    implements PlaybackForegroundService {
  PlatformPlaybackForegroundService({MethodChannel? channel})
    : _channel = channel ?? const MethodChannel(_channelName);

  static const _channelName = 'com.hanestl.flule34/playback_service';

  final MethodChannel _channel;

  @override
  Future<void> start({String? title}) async {
    if (!_supported) {
      return;
    }
    try {
      await _channel.invokeMethod<void>('start', <String, Object?>{
        'title': title,
      });
    } on PlatformException {
      // Android 12+ 从后台启动前台服务会被系统拒绝；播放继续，只是失去常驻保障。
    } on MissingPluginException {
      // 单元测试和非 Android 平台没有原生实现。
    }
  }

  @override
  Future<void> stop() async {
    if (!_supported) {
      return;
    }
    try {
      await _channel.invokeMethod<void>('stop');
    } on PlatformException {
      // 原生停止失败不影响用户可见行为。
    } on MissingPluginException {
      // 单元测试和非 Android 平台没有原生实现。
    }
  }

  bool get _supported =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;
}
