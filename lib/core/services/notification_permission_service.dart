import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

final notificationPermissionService = PlatformNotificationPermissionService();

abstract interface class NotificationPermissionService {
  Future<void> requestOnceIfNeeded();

  Future<void> openSettings();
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
  Future<void>? _pendingRequest;

  bool get isSupported =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  @override
  Future<void> requestOnceIfNeeded() {
    if (!isSupported) {
      return Future<void>.value();
    }
    return _pendingRequest ??= _request().whenComplete(() {
      _pendingRequest = null;
    });
  }

  Future<void> _request() async {
    try {
      final preferences = await _preferences();
      if (preferences.getBool(promptedKey) ?? false) {
        return;
      }
      final decision = await _channel.invokeMethod<bool>('requestPermission');
      if (decision != null) {
        await preferences.setBool(promptedKey, true);
      }
    } on PlatformException {
      // 系统拒绝或插件不可用时静默跳过：通知只是增强，不应阻塞启动。
    } on MissingPluginException {
      // 测试环境与非 Android 实现没有对应通道。
    }
  }

  @override
  Future<void> openSettings() async {
    if (!isSupported) {
      return;
    }
    try {
      await _channel.invokeMethod<void>('openSettings');
    } on PlatformException {
      return;
    } on MissingPluginException {
      return;
    }
  }
}
