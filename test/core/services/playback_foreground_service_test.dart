import 'package:flule34/core/services/playback_foreground_service.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel('com.hanestl.flule34/playback_service');
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
  });

  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  void mockChannel({bool Function(MethodCall)? acknowledge}) {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return acknowledge?.call(call) ?? true;
        });
  }

  test('启动前台服务时不传递媒体元数据', () async {
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await service.setActive(true);

    expect(calls, hasLength(1));
    expect(calls.single.method, 'start');
    expect(calls.single.arguments, isNull);
  });

  test('连续播放和暂停事件只各发一次且保持顺序', () async {
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await Future.wait([
      service.setActive(true),
      service.setActive(true),
      service.setActive(false),
      service.setActive(false),
    ]);

    expect(calls.map((call) => call.method), ['start', 'stop']);
  });

  test('系统拒绝启动后允许重试', () async {
    mockChannel(acknowledge: (call) => calls.length > 1);
    final service = PlatformPlaybackForegroundService();

    await service.setActive(true);
    await service.setActive(true);
    await service.setActive(false);

    expect(calls.map((call) => call.method), ['start', 'start', 'stop']);
  });

  test('没有原生实现时静默降级', () async {
    final service = PlatformPlaybackForegroundService();

    await expectLater(service.setActive(true), completes);
    await expectLater(service.setActive(false), completes);
    expect(calls, isEmpty);
  });

  test('非 Android 平台不调用原生通道', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await service.setActive(true);
    await service.setActive(false);

    expect(calls, isEmpty);
  });
}
