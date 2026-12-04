import 'package:flule34/l10n/ui_localization.dart';
import 'package:material_ui/material_ui.dart';

import '../../core/models/video_models.dart';
import '../../shared/transient_focus.dart';
import 'data/local_library_repository.dart';
import 'local_library_name_dialog.dart';

Future<String?> manageVideoLocalLibraries({
  required BuildContext context,
  required LocalLibraryRepository repository,
  required VideoItem video,
}) async {
  var libraries = await repository.watchLibraries().first;
  if (!context.mounted) {
    return null;
  }
  if (libraries.isEmpty) {
    final name = await showLocalLibraryNameDialog(
      context,
      title: '新建本地库',
      hintText: context.uiText('例如：喜欢的动画、待整理'),
    );
    if (name == null || !context.mounted) {
      return null;
    }
    final id = await repository.createLibrary(name);
    libraries = await repository.watchLibraries().first;
    // 刚创建的库理论上一定在列表里；万一被并发删除也不能抛 StateError
    // （firstWhere 无 orElse 时会抛 "No element"），退回用输入的名字提示。
    final library = libraries.where((item) => item.id == id).firstOrNull;
    await repository.addVideo(libraryId: id, video: video);
    return '已加入“${library?.name ?? name.trim()}”。';
  }

  final containedIds = repository is SourceAwareLocalLibraryRepository
      ? await (repository as SourceAwareLocalLibraryRepository)
            .libraryIdsForVideoItem(video)
      : await repository.libraryIdsForVideo(video.id);
  if (!context.mounted) {
    return null;
  }
  final selected = await runWithoutRestoringInputFocus(
    context,
    () => showModalBottomSheet<int>(
      context: context,
      requestFocus: false,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: ListView(
          shrinkWrap: true,
          padding: const EdgeInsets.only(bottom: 16),
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 4, 20, 12),
              child: AppText(
                '选择本地库',
                style: Theme.of(context).textTheme.titleLarge,
              ),
            ),
            for (final library in libraries)
              ListTile(
                leading: const Icon(Icons.video_library_outlined),
                title: Text(library.name),
                trailing: containedIds.contains(library.id)
                    ? const Icon(Icons.check_circle)
                    : null,
                onTap: () => Navigator.of(context).pop(library.id),
              ),
            ListTile(
              leading: const Icon(Icons.create_new_folder_outlined),
              title: const AppText('新建本地库'),
              onTap: () => Navigator.of(context).pop(-1),
            ),
          ],
        ),
      ),
    ),
  );
  if (selected == null || !context.mounted) {
    return null;
  }
  if (selected == -1) {
    final name = await showLocalLibraryNameDialog(
      context,
      title: '新建本地库',
      hintText: context.uiText('例如：喜欢的动画、待整理'),
    );
    if (name == null || !context.mounted) {
      return null;
    }
    final id = await repository.createLibrary(name);
    await repository.addVideo(libraryId: id, video: video);
    return '已加入“${name.trim()}”。';
  }
  final library = libraries.where((item) => item.id == selected).firstOrNull;
  if (library == null) {
    return '该本地库已不存在，请重新选择。';
  }
  if (containedIds.contains(library.id)) {
    if (repository is SourceAwareLocalLibraryRepository) {
      await (repository as SourceAwareLocalLibraryRepository).removeVideoItem(
        libraryId: library.id,
        video: video,
      );
    } else {
      await repository.removeVideo(libraryId: library.id, videoId: video.id);
    }
    return '已从“${library.name}”移出。';
  }
  await repository.addVideo(libraryId: library.id, video: video);
  return '已加入“${library.name}”。';
}
