import 'dart:async';

import 'helpers/fake_better_player_platform.dart';

/// Flutter 测试的统一入口：安装 better_player 假平台，避免默认占位实现抛错。
Future<void> testExecutable(FutureOr<void> Function() testMain) async {
  installFakeBetterPlayerPlatform();
  await testMain();
}
