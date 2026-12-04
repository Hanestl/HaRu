import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// 后台播放期间维持 Android 前台服务。
///
/// better_player 1.33 只用 media3 的 PlayerNotificationManager 发媒体通知，不再提供
/// 旧 vendored 包里的前台服务；缺少前台服务时 Doze 会掐断 HLS / 长连接，进程也更容易被回收。
abstract interface class PlaybackForegroundService {
  Future<void> setActive(bool active);
}

final class PlatformPlaybackForegroundService
    implements PlaybackForegroundService {
  PlatformPlaybackForegroundService({MethodChannel? channel})
    : _channel = channel ?? const MethodChannel(_channelName);

  static const _channelName = 'com.hanestl.flule34/playback_service';

  final MethodChannel _channel;
  Future<void> _pending = Future<void>.value();
  bool _active = false;

  @override
  Future<void> setActive(bool active) {
    if (kIsWeb || defaultTargetPlatform != TargetPlatform.android) {
      return Future<void>.value();
    }
    return _pending = _pending.then((_) async {
      if (_active == active) {
        return;
      }
      try {
        final acknowledged = await _channel.invokeMethod<bool>(
          active ? 'start' : 'stop',
        );
        if (acknowledged == true) {
          _active = active;
        }
      } on PlatformException {
        return;
      } on MissingPluginException {
        return;
      }
    });
  }
}
