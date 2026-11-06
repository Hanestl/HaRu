import 'dart:async';

import 'package:flule34/l10n/ui_localization.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';

import '../app/providers.dart';
import '../app/router/route_names.dart';
import '../core/logging/app_log_service.dart';
import '../core/models/video_models.dart';
import '../core/services/predictive_prefetch_service.dart';
import '../features/settings/data/app_settings_repository.dart';
import '../features/settings/domain/app_settings.dart';
import 'error_view.dart';
import 'video_card.dart';
import 'video_collection_layout.dart';
import 'video_list_filters.dart';

class VideoFeed extends ConsumerStatefulWidget {
  const VideoFeed({
    super.key,
    required this.loadPage,
    this.refreshPage,
    this.emptyMessage = '没有找到视频。',
    this.itemFilter,
    this.initialItems = const [],
    this.showSearchAndFilters = false,
    this.searchHint = '搜索已加载的视频',
    this.sortNewest = false,
    this.active = true,
    this.onItemsLoaded,
    this.prefetchService,
    this.contextActionLabel,
    this.onContextAction,
    this.filterOptions = const VideoListFilterOptions(),
    this.loadFilteredPage,
    this.serverSideSorts = const {},
  });

  final Future<List<VideoItem>> Function(int page) loadPage;
  final Future<List<VideoItem>> Function(int page)? refreshPage;
  final String emptyMessage;
  final bool Function(VideoItem video)? itemFilter;
  final List<VideoItem> initialItems;
  final bool showSearchAndFilters;
  final String searchHint;
  final bool sortNewest;
  final bool active;
  final ValueChanged<List<VideoItem>>? onItemsLoaded;
  final PredictivePrefetchService? prefetchService;
  final String? contextActionLabel;
  final Future<void> Function(VideoItem video)? onContextAction;
  final VideoListFilterOptions filterOptions;
  final Future<List<VideoItem>> Function(int page, VideoListFilters filters)?
  loadFilteredPage;
  final Set<VideoListSort> serverSideSorts;

  @override
  ConsumerState<VideoFeed> createState() => _VideoFeedState();
}

class _VideoFeedState extends ConsumerState<VideoFeed>
    with AutomaticKeepAliveClientMixin {
  final ScrollController _scrollController = ScrollController();
  final TextEditingController _searchController = TextEditingController();
  final List<VideoItem> _videos = [];
  var _page = 1;
  var _loading = false;
  var _hasLoadedOnce = false;
  var _hasMore = true;
  String? _error;
  String _query = '';
  VideoListFilters _filters = const VideoListFilters();
  Completer<void>? _loadCompleter;
  var _pendingReset = false;
  var _pendingForceRefresh = false;
  late final AppSettingsRepository _settingsRepository;

  @override
  void initState() {
    super.initState();
    _settingsRepository = ref.read(appSettingsRepositoryProvider)
      ..addListener(_onSettingsChanged);
    _videos.addAll(widget.initialItems);
    _scrollController.addListener(_onScroll);
    if (widget.active) {
      _load(reset: true);
    }
  }

  @override
  void didUpdateWidget(covariant VideoFeed oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (_videos.isEmpty &&
        oldWidget.initialItems.isEmpty &&
        widget.initialItems.isNotEmpty) {
      _videos.addAll(widget.initialItems);
    }
    if (!oldWidget.active && widget.active && !_hasLoadedOnce) {
      _load(reset: true);
    }
  }

  @override
  void dispose() {
    _scrollController
      ..removeListener(_onScroll)
      ..dispose();
    _searchController.dispose();
    _settingsRepository.removeListener(_onSettingsChanged);
    super.dispose();
  }

  void _onSettingsChanged() {
    if (mounted) setState(() {});
  }

  void _onScroll() {
    if (!widget.active) return;
    if (_scrollController.position.extentAfter < 800) {
      _load(reset: false);
    }
  }

  /// 合并排队中的刷新请求。
  ///
  /// 拉取期间到达的 reset 请求不再各自发起一轮加载，而是记成待办，由当前
  /// 这一轮在收尾时补跑一次；forceRefresh 取逻辑或，避免排队请求把强制刷新
  /// 降级成普通刷新。所有排队调用方 await 的是同一条 future，因此
  /// RefreshIndicator 之类不会在真实刷新结束前提前收起。
  Future<void> _load({required bool reset, bool forceRefresh = false}) {
    if (!reset && !_hasMore) {
      return Future<void>.value();
    }
    if (_loading) {
      if (!reset) {
        return Future<void>.value();
      }
      _pendingReset = true;
      _pendingForceRefresh = _pendingForceRefresh || forceRefresh;
      return _loadCompleter?.future ?? Future<void>.value();
    }
    return _runLoad(reset: reset, forceRefresh: forceRefresh);
  }

  /// 单飞执行：整个合并周期内 _loading 始终为 true，_loadCompleter 也只指向
  /// 这一个 completer，中途到达的请求只能排队，不会与当前加载并发改写
  /// _page / _videos。
  Future<void> _runLoad({
    required bool reset,
    required bool forceRefresh,
  }) async {
    final completer = Completer<void>();
    _loadCompleter = completer;
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      var nextReset = reset;
      var nextForceRefresh = forceRefresh;
      while (true) {
        await _loadPage(reset: nextReset, forceRefresh: nextForceRefresh);
        if (!mounted || !_pendingReset) {
          break;
        }
        nextReset = true;
        nextForceRefresh = _pendingForceRefresh;
        _pendingReset = false;
        _pendingForceRefresh = false;
      }
    } finally {
      _pendingReset = false;
      _pendingForceRefresh = false;
      if (mounted) {
        setState(() => _loading = false);
      }
      if (!completer.isCompleted) {
        completer.complete();
      }
      if (identical(_loadCompleter, completer)) {
        _loadCompleter = null;
      }
    }
  }

  Future<void> _loadPage({
    required bool reset,
    bool forceRefresh = false,
  }) async {
    setState(() {
      _error = null;
      if (reset) {
        _page = 1;
        _hasMore = true;
      }
    });
    try {
      var attempts = 0;
      do {
        final firstResetPage = reset && attempts == 0;
        final page =
            await (firstResetPage && forceRefresh && widget.refreshPage != null
                ? widget.refreshPage!(_page)
                : widget.loadFilteredPage?.call(_page, _filters) ??
                      widget.loadPage(_page));
        if (!mounted) {
          return;
        }
        // 首屏网络结果按 ID 回填种子元信息：网站的 genre/相关视频页只给
        // 封面和标题，缺失的时长、发布时间、评分、观看数由种子补全。
        var resolvedPage = page;
        if (firstResetPage && widget.initialItems.isNotEmpty) {
          final seedMetadata = <String, VideoItem>{
            for (final item in widget.initialItems) item.id: item,
          };
          resolvedPage = page
              .map((item) {
                final seed = seedMetadata[item.id];
                return seed == null ? item : item.mergeMissingFrom(seed);
              })
              .toList(growable: false);
        }
        final existingIds = firstResetPage
            ? <String>{}
            : _videos.map((item) => item.id).toSet();
        final newItems = resolvedPage
            .where((item) => existingIds.add(item.id))
            .toList(growable: false);
        setState(() {
          _hasLoadedOnce = true;
          if (firstResetPage) {
            _videos.clear();
          }
          _videos.addAll(newItems);
          _page += 1;
          // 网站不同列表的分页数量并不完全一致。只要本页仍返回了新内容，
          // 就允许再探测一页；最后一页之后的空响应会可靠地结束分页。
          _hasMore = page.isNotEmpty && newItems.isNotEmpty;
        });
        widget.onItemsLoaded?.call(List.unmodifiable(_videos));
        attempts += 1;
      } while (widget.active &&
          _hasMore &&
          attempts < 3 &&
          _visibleVideos().length < 8);
    } catch (error) {
      if (!mounted) {
        return;
      }
      unawaited(
        AppLogService.instance.warning(
          '视频流加载失败；错误=$error',
          component: 'video_feed',
        ),
      );
      setState(() => _error = friendlyErrorMessage(error));
    }
  }

  @override
  Widget build(BuildContext context) {
    super.build(context);
    if (!widget.active && _videos.isEmpty) {
      return const SizedBox.shrink();
    }
    final visibleVideos = _visibleVideos();
    final layout = _settingsRepository.settings.videoLayout;
    final body = _buildBody(context, visibleVideos, layout);
    if (!widget.showSearchAndFilters) {
      return body;
    }
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 10, 12, 4),
          child: SearchBar(
            controller: _searchController,
            leading: const Icon(Icons.search),
            hintText: context.uiText(widget.searchHint),
            trailing: [
              if (_query.isNotEmpty)
                IconButton(
                  tooltip: context.uiText('清除搜索'),
                  onPressed: () {
                    _searchController.clear();
                    setState(() => _query = '');
                  },
                  icon: const Icon(Icons.close),
                ),
              IconButton(
                tooltip: context.uiText('筛选'),
                onPressed: _showFilters,
                icon: Badge(
                  isLabelVisible: _filters.activeCount > 0,
                  label: Text('${_filters.activeCount}'),
                  child: const Icon(Icons.tune),
                ),
              ),
            ],
            onChanged: (value) => setState(() => _query = value.trim()),
            onSubmitted: (_) => unawaited(_load(reset: false)),
          ),
        ),
        Expanded(child: body),
      ],
    );
  }

  Widget _buildBody(
    BuildContext context,
    List<VideoItem> visibleVideos,
    ContentLayout layout,
  ) {
    if (_videos.isEmpty && _loading) {
      return const Center(child: CircularProgressIndicator());
    }
    if (_videos.isEmpty && _error != null) {
      return _StateMessage(
        icon: Icons.cloud_off_outlined,
        message: _error!,
        actionLabel: '重试',
        onAction: () => _load(reset: true),
      );
    }
    if (_videos.isEmpty) {
      return _StateMessage(
        icon: Icons.video_library_outlined,
        message: widget.emptyMessage,
      );
    }
    if (visibleVideos.isEmpty && !_loading) {
      return _StateMessage(
        icon: Icons.visibility_off_outlined,
        message: _hasMore ? '当前已加载内容没有匹配项。' : '没有符合搜索和筛选条件的视频。',
        actionLabel: _hasMore ? '继续加载并查找' : null,
        onAction: _hasMore ? () => _load(reset: false) : null,
      );
    }

    return RefreshIndicator(
      onRefresh: () => _load(reset: true, forceRefresh: true),
      child: CustomScrollView(
        controller: _scrollController,
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          VideoCollectionSliver(
            layout: layout,
            itemCount: visibleVideos.length,
            itemBuilder: (context, index, compact) =>
                _videoCard(visibleVideos[index], compact: compact),
          ),
          SliverToBoxAdapter(child: _footer(context)),
        ],
      ),
    );
  }

  Widget _videoCard(VideoItem video, {bool compact = false}) {
    return VideoCard(
      video: video,
      compact: compact,
      contextActionLabel: widget.contextActionLabel,
      onContextAction: widget.onContextAction == null
          ? null
          : () async {
              await widget.onContextAction!(video);
              if (!mounted) return;
              setState(() {
                _videos.removeWhere(
                  (item) => item.contentKey == video.contentKey,
                );
              });
            },
      onTap: () {
        final PredictivePrefetchService prefetch =
            widget.prefetchService ??
            ref.read<PredictivePrefetchService>(
              predictivePrefetchServiceProvider,
            );
        prefetch.prioritizeForeground(
          adoptKey: PredictivePrefetchKey.video(video.id, siteId: video.siteId),
        );
        context.pushNamed(
          AppRouteNames.video,
          pathParameters: {'id': video.id, 'slug': video.slug},
          queryParameters: {'site': video.siteId},
          extra: video,
        );
      },
    );
  }

  Widget _footer(BuildContext context) {
    if (_loading) {
      return const Padding(
        padding: EdgeInsets.all(20),
        child: Center(child: CircularProgressIndicator()),
      );
    }
    if (_error != null) {
      return Padding(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 24),
        child: Column(
          children: [
            AppText(
              _error!,
              textAlign: TextAlign.center,
              style: TextStyle(color: Theme.of(context).colorScheme.error),
            ),
            const SizedBox(height: 8),
            OutlinedButton.icon(
              onPressed: () => _page == 1
                  ? _load(reset: true, forceRefresh: true)
                  : _load(reset: false),
              icon: const Icon(Icons.refresh),
              label: AppText(_page == 1 ? '重试刷新' : '重试加载下一页'),
            ),
          ],
        ),
      );
    }
    return Padding(
      padding: const EdgeInsets.all(20),
      child: Center(child: AppText(_hasMore ? '继续向下滚动以加载更多' : '已经到底了')),
    );
  }

  @override
  bool get wantKeepAlive => true;

  bool _isVisible(VideoItem video) {
    return widget.itemFilter?.call(video) ?? true;
  }

  List<VideoItem> _visibleVideos() {
    final source = _videos.where(_isVisible).toList(growable: false);
    if (widget.sortNewest && !widget.showSearchAndFilters) {
      return filterAndSortVideos(
        source,
        filters: const VideoListFilters(sort: VideoListSort.newest),
      );
    }
    if (!widget.showSearchAndFilters) {
      return source;
    }
    final localFilters = widget.serverSideSorts.contains(_filters.sort)
        ? _filters.copyWith(sort: VideoListSort.sourceOrder)
        : _filters;
    return filterAndSortVideos(source, query: _query, filters: localFilters);
  }

  Future<void> _showFilters() async {
    final selected = await showVideoListFilters(
      context,
      initialValue: _filters,
      title: '筛选视频',
      options: widget.filterOptions,
    );
    if (selected == null || !mounted) {
      return;
    }
    final needsServerReload =
        widget.loadFilteredPage != null &&
        (widget.serverSideSorts.contains(_filters.sort) ||
            widget.serverSideSorts.contains(selected.sort)) &&
        selected.sort != _filters.sort;
    setState(() => _filters = selected);
    if (needsServerReload) {
      await _load(reset: true, forceRefresh: true);
      return;
    }
    if (_visibleVideos().length < 8) {
      unawaited(_load(reset: false));
    }
  }
}

class _StateMessage extends StatelessWidget {
  const _StateMessage({
    required this.icon,
    required this.message,
    this.actionLabel,
    this.onAction,
  });

  final IconData icon;
  final String message;
  final String? actionLabel;
  final VoidCallback? onAction;

  @override
  Widget build(BuildContext context) {
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(32),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 48),
            const SizedBox(height: 16),
            AppText(message, textAlign: TextAlign.center),
            if (actionLabel != null) ...[
              const SizedBox(height: 16),
              FilledButton(onPressed: onAction, child: AppText(actionLabel!)),
            ],
          ],
        ),
      ),
    );
  }
}
