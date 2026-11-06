import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Android 13 起发送通知需要用户授权。
///
/// 未授权时，下载进度通知与后台播放前台服务的通知都会被系统隐藏；
/// 媒体会话通知虽然豁免，但前台服务仍依赖通知的存在感。这里在首次启动后
/// 询问一次，并把“已询问”写入本地偏好，避免每次冷启动重复弹窗。
abstract interface class NotificationPermissionService {
  /// 每个安装只询问一次；已询问过或非 Android 平台时直接返回。
  Future<void> requestOnceIfNeeded();
}

final class PlatformNotificationPermissionService
    implements NotificationPermissionService {
  PlatformNotificationPermissionService({
    MethodChannel? channel,
    Future<SharedPreferences> Function()? preferences,
  }) : _channel = channel ?? const MethodChannel(channelName),
       _preferences = preferences ?? SharedPreferences.getInstance;

  static const channelName = 'com.hanestl.flule34/notifications';
  static const promptedKey = 'flule34.notifications.permission_prompted';

  final MethodChannel _channel;
  final Future<SharedPreferences> Function() _preferences;

  @override
  Future<void> requestOnceIfNeeded() async {
    if (kIsWeb || defaultTargetPlatform != TargetPlatform.android) {
      return;
    }
    try {
      final preferences = await _preferences();
      if (preferences.getBool(promptedKey) ?? false) {
        return;
      }
      await _channel.invokeMethod<bool>('requestPermission');
      await preferences.setBool(promptedKey, true);
    } on PlatformException {
      // 系统拒绝或插件不可用时静默跳过：通知只是增强，不应阻塞启动。
    } on MissingPluginException {
      // 测试环境与非 Android 实现没有对应通道。
    }
  }
}
