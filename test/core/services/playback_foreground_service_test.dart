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

  void mockChannel() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
          calls.add(call);
          return null;
        });
  }

  test('播放时以视频标题启动前台服务', () async {
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await service.start(title: '测试视频');

    expect(calls, hasLength(1));
    expect(calls.single.method, 'start');
    expect(calls.single.arguments, <String, Object?>{'title': '测试视频'});
  });

  test('暂停时停止前台服务', () async {
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await service.stop();

    expect(calls, hasLength(1));
    expect(calls.single.method, 'stop');
  });

  test('没有原生实现时静默降级', () async {
    final service = PlatformPlaybackForegroundService();

    await expectLater(service.start(title: '无实现'), completes);
    await expectLater(service.stop(), completes);
    expect(calls, isEmpty);
  });

  test('非 Android 平台不调用原生通道', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    mockChannel();
    final service = PlatformPlaybackForegroundService();

    await service.start(title: 'iOS');
    await service.stop();

    expect(calls, isEmpty);
  });
}
