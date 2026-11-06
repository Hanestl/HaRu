import 'package:flule34/core/services/notification_permission_service.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel(
    PlatformNotificationPermissionService.channelName,
  );
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    SharedPreferences.setMockInitialValues(<String, Object>{});
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
  });

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  void mockChannel({bool granted = true}) {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return granted;
        });
  }

  test('首次启动请求一次通知权限', () async {
    mockChannel();
    final service = PlatformNotificationPermissionService();

    await service.requestOnceIfNeeded();

    expect(calls, hasLength(1));
    expect(calls.single.method, 'requestPermission');
  });

  test('询问过后不再重复请求', () async {
    mockChannel();
    final service = PlatformNotificationPermissionService();

    await service.requestOnceIfNeeded();
    await service.requestOnceIfNeeded();

    expect(calls, hasLength(1));
  });

  test('原生通道失败时静默降级', () async {
    final service = PlatformNotificationPermissionService();

    await expectLater(service.requestOnceIfNeeded(), completes);
    expect(calls, isEmpty);
  });

  test('非 Android 平台不请求通知权限', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    mockChannel();
    final service = PlatformNotificationPermissionService();

    await service.requestOnceIfNeeded();

    expect(calls, isEmpty);
  });
}
