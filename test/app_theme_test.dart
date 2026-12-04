import 'package:flule34/app/theme/app_theme.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

void main() {
  test('Android 页面过渡背景与 Scaffold 背景一致', () {
    final transition =
        AppTheme.dark.pageTransitionsTheme.builders[TargetPlatform.android]
            as PredictiveBackPageTransitionsBuilder;

    expect(transition.fallbackColor, AppTheme.dark.scaffoldBackgroundColor);
  });

  test('搜索框与卡片使用统一的无阴影柔和表面', () {
    final theme = AppTheme.light;

    expect(theme.cardTheme.elevation, 0);
    expect(theme.searchBarTheme.elevation?.resolve(const {}), 0);
    expect(
      theme.searchBarTheme.backgroundColor?.resolve(const {}),
      theme.colorScheme.surfaceContainerLow,
    );
  });
}
