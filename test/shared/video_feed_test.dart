import 'dart:async';

import 'package:flule34/app/providers.dart';
import 'package:flule34/core/models/video_models.dart';
import 'package:flule34/core/services/translation_service.dart';
import 'package:flule34/features/settings/data/app_settings_repository.dart';
import 'package:flule34/features/settings/data/app_settings_store.dart';
import 'package:flule34/features/settings/domain/app_settings.dart';
import 'package:flule34/shared/video_feed.dart';
import 'package:flule34/shared/video_list_filters.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_staggered_grid_view/flutter_staggered_grid_view.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

void main() {
  testWidgets('频道隐藏后在途首屏返回不再自动连拉后续页', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);
    final response = Completer<List<VideoItem>>();
    final pages = <int>[];
    var active = true;
    late StateSetter update;
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: StatefulBuilder(
              builder: (context, setState) {
                update = setState;
                return VideoFeed(
                  active: active,
                  loadPage: (page) {
                    pages.add(page);
                    return response.future;
                  },
                );
              },
            ),
          ),
        ),
      ),
    );
    expect(pages, [1]);
    update(() => active = false);
    await tester.pump();
    response.complete(const [VideoItem(id: '1', title: '首屏', slug: 'first')]);
    await tester.pumpAndSettle();
    expect(pages, [1]);
  });

  testWidgets('下一页加载失败时在列表底部提供原位重试', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);
    var allowPageTwo = false;

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              loadPage: (page) async {
                if (page == 1) {
                  return const [
                    VideoItem(id: '1', title: '第一页', slug: 'first'),
                    VideoItem(id: '2', title: '第一页 2', slug: 'first-2'),
                    VideoItem(id: '3', title: '第一页 3', slug: 'first-3'),
                    VideoItem(id: '4', title: '第一页 4', slug: 'first-4'),
                    VideoItem(id: '5', title: '第一页 5', slug: 'first-5'),
                  ];
                }
                if (page == 2 && !allowPageTwo) {
                  throw Exception('分页网络错误');
                }
                if (page == 2) {
                  return const [
                    VideoItem(id: '6', title: '第二页', slug: 'second'),
                  ];
                }
                return const [];
              },
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.fling(
      find.byType(CustomScrollView),
      const Offset(0, -5000),
      10000,
    );
    await tester.pumpAndSettle();

    expect(find.text('重试加载下一页'), findsOneWidget);
    expect(find.textContaining('分页网络错误'), findsOneWidget);
    allowPageTwo = true;
    await tester.tap(find.text('重试加载下一页'));
    await tester.pumpAndSettle();

    expect(find.text('第二页'), findsOneWidget);
  });

  testWidgets('收藏和历史样式的视频流提供搜索与筛选入口', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              showSearchAndFilters: true,
              searchHint: '搜索收藏的视频',
              loadPage: (page) async => page == 1
                  ? const [
                      VideoItem(id: '1', title: 'Hydra 精选', slug: 'hydra'),
                      VideoItem(id: '2', title: '其他视频', slug: 'other'),
                      VideoItem(id: '3', title: '填充 3', slug: 'fill-3'),
                      VideoItem(id: '4', title: '填充 4', slug: 'fill-4'),
                      VideoItem(id: '5', title: '填充 5', slug: 'fill-5'),
                      VideoItem(id: '6', title: '填充 6', slug: 'fill-6'),
                      VideoItem(id: '7', title: '填充 7', slug: 'fill-7'),
                      VideoItem(id: '8', title: '填充 8', slug: 'fill-8'),
                    ]
                  : const [],
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('搜索收藏的视频'), findsOneWidget);
    expect(find.byTooltip('筛选'), findsOneWidget);
    await tester.enterText(find.byType(SearchBar), 'Hydra');
    await tester.pump();

    expect(find.text('Hydra 精选'), findsOneWidget);
    expect(find.text('其他视频'), findsNothing);
  });

  testWidgets('刷新期间保留旧列表，直到新内容加载完成', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);
    final refreshed = Completer<List<VideoItem>>();

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              loadPage: (page) async => page == 1
                  ? const [VideoItem(id: '1', title: '旧内容', slug: 'old')]
                  : const [],
              refreshPage: (_) => refreshed.future,
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    await tester.drag(find.byType(CustomScrollView), const Offset(0, 400));
    await tester.pump();

    expect(find.text('旧内容'), findsOneWidget);

    refreshed.complete(const [VideoItem(id: '2', title: '新内容', slug: 'new')]);
    await tester.pumpAndSettle();

    expect(find.text('旧内容'), findsNothing);
    expect(find.text('新内容'), findsOneWidget);
  });

  testWidgets('加载期间连续改服务端排序会合并成一次补跑，并用最新条件', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);
    final sorts = <VideoListSort>[];
    final pending = Completer<List<VideoItem>>();
    var hangNext = false;

    Future<List<VideoItem>> load(int page, VideoListFilters filters) {
      if (page != 1) {
        return Future.value(const <VideoItem>[]);
      }
      sorts.add(filters.sort);
      if (hangNext) {
        hangNext = false;
        return pending.future;
      }
      return Future.value([
        VideoItem(
          id: filters.sort.name,
          title: '内容-${filters.sort.name}',
          slug: filters.sort.name,
        ),
      ]);
    }

    // 刷新在途时 RefreshIndicator 一直在动，不能用 pumpAndSettle。
    Future<void> settleUi() async {
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 400));
      await tester.pump(const Duration(milliseconds: 400));
    }

    Future<void> changeSort(String label) async {
      await tester.tap(find.byTooltip('筛选'));
      await settleUi();
      await tester.tap(find.byType(DropdownButtonFormField<VideoListSort>));
      await settleUi();
      await tester.tap(find.text(label).last);
      await settleUi();
      await tester.tap(find.text('应用'));
      await settleUi();
    }

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              showSearchAndFilters: true,
              loadPage: (page) => load(page, const VideoListFilters()),
              loadFilteredPage: load,
              serverSideSorts: const {
                VideoListSort.sourceOrder,
                VideoListSort.popular,
                VideoListSort.oldest,
              },
              filterOptions: const VideoListFilterOptions(
                sorts: [
                  VideoListSort.sourceOrder,
                  VideoListSort.popular,
                  VideoListSort.oldest,
                ],
                showDuration: false,
                showMinRating: false,
                showMinVotes: false,
              ),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(sorts, [VideoListSort.sourceOrder]);

    // 下拉刷新进入在途状态，随后连续两次改服务端排序：两次都应排队。
    hangNext = true;
    await tester.drag(find.byType(CustomScrollView), const Offset(0, 400));
    await tester.pump();
    await changeSort('最热');
    await changeSort('最早');
    expect(sorts, [VideoListSort.sourceOrder, VideoListSort.sourceOrder]);

    pending.complete(const [
      VideoItem(id: 'old', title: '内容-sourceOrder', slug: 'old'),
    ]);
    await tester.pumpAndSettle();

    // 合并成一次补跑，并采用最后选中的排序。
    expect(sorts, [
      VideoListSort.sourceOrder,
      VideoListSort.sourceOrder,
      VideoListSort.oldest,
    ]);
    expect(find.text('内容-oldest'), findsOneWidget);
  });

  testWidgets('全局视频布局设置会让通用视频流切换为两列', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    await settings.setVideoLayout(ContentLayout.doubleColumn);
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              loadPage: (page) async => page == 1
                  ? const [
                      VideoItem(id: '1', title: '第一条', slug: 'first'),
                      VideoItem(id: '2', title: '第二条', slug: 'second'),
                    ]
                  : const [],
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.byType(SliverMasonryGrid), findsOneWidget);
    expect(find.text('第一条'), findsOneWidget);
    expect(find.text('第二条'), findsOneWidget);
  });

  testWidgets('首屏用种子元信息回填缺失统计字段', (tester) async {
    final settings = AppSettingsRepository(_MemorySettingsStore());
    addTearDown(settings.dispose);
    await settings.load();
    final container = ProviderContainer(
      overrides: [
        appSettingsRepositoryProvider.overrideWithValue(settings),
        translationServiceProvider.overrideWith(_memoryTranslationService),
      ],
    );
    addTearDown(container.dispose);
    List<VideoItem>? loaded;

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          home: Scaffold(
            body: VideoFeed(
              // 种子来自首页 section，带完整统计信息。
              initialItems: const [
                VideoItem(
                  id: '1',
                  title: '种子标题',
                  slug: '1',
                  duration: '12:34',
                  publishedLabel: '• 3天前',
                  rating: 95,
                  ratingVotes: 100,
                  views: 12345,
                  creatorLabel: '作者A',
                ),
              ],
              // 网络首屏（genre 页）只给封面和标题。
              loadPage: (page) async => page == 1
                  ? const [VideoItem(id: '1', title: '网络标题', slug: '1')]
                  : const [],
              onItemsLoaded: (items) => loaded = items,
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    final merged = loaded!.first;
    expect(merged.title, '网络标题');
    expect(merged.duration, '12:34');
    expect(merged.publishedLabel, '• 3天前');
    expect(merged.rating, 95);
    expect(merged.ratingVotes, 100);
    expect(merged.views, 12345);
    expect(merged.creatorLabel, '作者A');
    // 网络结果自带的字段不回退为种子值。
    expect(merged.id, '1');
  });
}

TranslationService _memoryTranslationService(Ref ref) {
  final service = TranslationService.fromDictionary(
    settingsRepository: ref.watch(appSettingsRepositoryProvider),
    dictionary: const {},
  );
  ref.onDispose(service.dispose);
  return service;
}

final class _MemorySettingsStore implements AppSettingsStore {
  _MemorySettingsStore({Map<String, String> strings = const {}})
    : _strings = Map.of(strings);

  final Map<String, String> _strings;
  final Map<String, bool> _bools = {};

  @override
  Future<bool?> readBool(String key) async => _bools[key];

  @override
  Future<String?> readString(String key) async => _strings[key];

  @override
  Future<void> writeBool(String key, bool value) async {
    _bools[key] = value;
  }

  @override
  Future<void> writeString(String key, String value) async {
    _strings[key] = value;
  }

  @override
  Future<void> remove(String key) async {
    _strings.remove(key);
    _bools.remove(key);
  }
}
