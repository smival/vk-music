import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/foundation.dart' show kDebugMode;
import 'package:flutter/services.dart';
import 'package:webview_flutter/webview_flutter.dart';
import 'package:webview_flutter_android/webview_flutter_android.dart';

import 'player.dart';
import 'tracks.dart';

String appVersion = "";
final resumeEnabled = ValueNotifier<bool>(true);
int playbackMode = 0;
final downloadBitrate = ValueNotifier<int>(0);
const downloadFormats = {
  0: 'M4A (оригинал)',
  192: 'MP3 · 192 кбит/с',
  320: 'MP3 · 320 кбит/с',
};
final darkTheme = ValueNotifier<bool>(true);

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  appVersion = await mediaChannel.invokeMethod<String>("version") ?? "";
  darkTheme.value = await mediaChannel.invokeMethod<bool>('darkTheme') ?? true;
  resumeEnabled.value =
      await mediaChannel.invokeMethod<bool>('resumeEnabled') ?? true;
  playbackMode = await mediaChannel.invokeMethod<int>('mode') ?? 0;
  downloadBitrate.value =
      await mediaChannel.invokeMethod<int>('downloadBitrate') ?? 0;
  runApp(const MusicApp());
}

class MusicApp extends StatelessWidget {
  const MusicApp({super.key});
  @override
  Widget build(BuildContext context) => ValueListenableBuilder<bool>(
    valueListenable: darkTheme,
    builder: (_, dark, home) => MaterialApp(
      debugShowCheckedModeBanner: false,
      themeMode: dark ? ThemeMode.dark : ThemeMode.light,
      theme: ThemeData(colorSchemeSeed: Colors.blue),
      darkTheme: ThemeData(
        brightness: Brightness.dark,
        colorSchemeSeed: const Color(0xff68abff),
        scaffoldBackgroundColor: const Color(0xff101216),
        appBarTheme: const AppBarTheme(backgroundColor: Color(0xff101216)),
      ),
      home: home,
    ),
    child: const Music(),
  );
}

class SettingsScreen extends StatelessWidget {
  const SettingsScreen({super.key});
  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Настройки')),
    body: SafeArea(
      child: ListView(
        children: [
          ValueListenableBuilder<bool>(
            valueListenable: darkTheme,
            builder: (_, dark, child) => SwitchListTile(
              secondary: Icon(
                dark ? Icons.dark_mode_outlined : Icons.light_mode_outlined,
              ),
              title: const Text('Тёмная тема'),
              value: dark,
              onChanged: (value) async {
                darkTheme.value = value;
                try {
                  await mediaChannel.invokeMethod<bool>('darkTheme', value);
                } on PlatformException {
                  darkTheme.value = dark;
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(
                        content: Text('Не удалось сохранить тему'),
                      ),
                    );
                  }
                }
              },
            ),
          ),
          ValueListenableBuilder<bool>(
            valueListenable: resumeEnabled,
            builder: (_, enabled, child) => SwitchListTile(
              secondary: const Icon(Icons.play_circle_outline),
              title: const Text('Продолжать воспроизведение при запуске'),
              value: enabled,
              onChanged: (value) async {
                try {
                  resumeEnabled.value =
                      await mediaChannel.invokeMethod<bool>(
                        'resumeEnabled',
                        value,
                      ) ??
                      value;
                } on PlatformException {
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(
                        content: Text('Не удалось сохранить настройку'),
                      ),
                    );
                  }
                }
              },
            ),
          ),
          ValueListenableBuilder<int>(
            valueListenable: downloadBitrate,
            builder: (context, bitrate, _) => ListTile(
              leading: const Icon(Icons.file_download_outlined),
              title: const Text('Формат скачивания'),
              subtitle: Text(downloadFormats[bitrate]!),
              trailing: const Icon(Icons.expand_more),
              onTap: () async {
                final value = await showDialog<int>(
                  context: context,
                  builder: (ctx) => SimpleDialog(
                    title: const Text('Формат скачивания'),
                    children: [
                      for (final option in downloadFormats.entries)
                        ListTile(
                          title: Text(option.value),
                          trailing: option.key == bitrate
                              ? const Icon(Icons.check)
                              : null,
                          onTap: () => Navigator.pop(ctx, option.key),
                        ),
                    ],
                  ),
                );
                if (value == null || value == bitrate) return;
                try {
                  downloadBitrate.value =
                      await mediaChannel.invokeMethod<int>(
                        'downloadBitrate',
                        value,
                      ) ??
                      bitrate;
                } on PlatformException {
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(
                        content: Text('Не удалось сохранить формат'),
                      ),
                    );
                  }
                }
              },
            ),
          ),
          ListTile(
            leading: const Icon(Icons.info_outline),
            title: const Text("Версия приложения"),
            trailing: Text(appVersion),
          ),
        ],
      ),
    ),
  );
}

class Music extends StatefulWidget {
  const Music({super.key});
  @override
  State<Music> createState() => _MusicState();
}

class _MusicState extends State<Music> {
  // Native queue indices stay stable across changes of the visible filter.
  List<Track> tracks = [];
  int libraryCount = 0;
  List<int> cachedRows = [];
  final pages = PageController();
  final search = TextEditingController();
  bool searching = false;
  bool showingPlayer = false;
  bool exporting = false;
  int? exportPercent;
  int get sourceCount => cachedOnly ? cachedRows.length : libraryCount;
  List<int> get visibleRows {
    final query = search.text.trim().toLowerCase();
    final indices = cachedOnly
        ? cachedRows
        : List.generate(libraryCount, (i) => i);
    if (query.isEmpty) return indices;
    return indices.where((i) {
      final t = tracks[i];
      return t.title.toLowerCase().contains(query) ||
          t.artist.toLowerCase().contains(query);
    }).toList();
  }

  void openPage(int index) {
    FocusScope.of(context).unfocus();
    pages.animateToPage(
      index,
      duration: const Duration(milliseconds: 250),
      curve: Curves.easeOutCubic,
    );
  }

  void setLibrary(List<Track> rows) {
    tracks = rows;
    libraryCount = rows.length;
    cachedRows = [];
  }

  void setCached(List<Track> rows) {
    final all = tracks.take(libraryCount).toList();
    cachedRows = rows.map((t) {
      final i = all.indexWhere(
        (x) => x.id == t.id && x.index == t.index && x.title == t.title,
      );
      if (i >= 0) return i;
      all.add(t);
      return all.length - 1;
    }).toList();
    tracks = all;
  }

  Future<void> reveal() async {
    if (!visibleRows.contains(current)) setState(search.clear);
    if ((cachedOnly && !cachedRows.contains(current)) ||
        (!cachedOnly && current >= libraryCount)) {
      await offline();
    }
    if (!mounted) return;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || !listScroll.hasClients) return;
      final row = visibleRows.indexOf(current);
      if (row < 0) return;
      final pos = listScroll.position;
      final top = (row + 0.5) * rowHeight - pos.viewportDimension / 2;
      listScroll.animateTo(
        top.clamp(0.0, pos.maxScrollExtent).toDouble(),
        duration: const Duration(milliseconds: 300),
        curve: Curves.easeOutCubic,
      );
    });
  }

  Future<void> mode() async {
    final next = (playbackMode + 1) % 3;
    try {
      final value = await mediaChannel.invokeMethod<int>('mode', next);
      if (mounted) setState(() => playbackMode = value ?? next);
    } on PlatformException {
      message('Не удалось изменить режим');
    }
  }

  int previousArt = -1, nextArt = -1;
  int artDirection = 1;
  double artDrag = 0;
  int current = -1;
  int revision = 0;
  Widget art(int i, double size, {bool square = false}) => TrackArt(
    square: square,
    key: ValueKey((revision, i, tracks[i].id)),
    index: i,
    size: size,
  );

  Future<void> details(int i) async {
    final t = tracks[i];
    final stored = cachedRows.contains(i) || local.contains(t.index);
    List<dynamic>? audio;
    if (i == current) {
      try {
        audio = await mediaChannel.invokeListMethod<dynamic>('format', i);
      } on PlatformException {
        audio = null;
      }
    }
    if (!mounted || i >= tracks.length || tracks[i] != t) return;
    final info = <String, String>{
      'Номер в библиотеке': '${t.index}',
      'Длительность': t.duration.isNotEmpty
          ? t.duration
          : (i == current && duration > 0 ? clock(duration) : '—'),
      if (t.id.isNotEmpty) 'ID аудиозаписи': t.id.split('_').last,
      if (t.id.contains('_')) 'ID владельца': t.id.split('_').first,
      'На устройстве': stored
          ? 'Сохранено'
          : downloads.containsKey(t.index)
          ? 'Загружается'
          : 'Не сохранено',
      'Дата добавления': t.added,
    };
    if (audio != null && audio.length == 4) {
      if (audio[0] is String) info['Формат'] = audio[0] as String;
      if (audio[1] > 0) info['Битрейт'] = '${(audio[1] / 1000).round()} кбит/с';
      if (audio[2] > 0) info['Частота'] = '${audio[2]} Гц';
      if (audio[3] > 0) info['Каналов'] = '${audio[3]}';
    }
    await showModalBottomSheet<void>(
      context: context,
      useSafeArea: true,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              art(i, 152),
              const SizedBox(height: 16),
              Text(
                t.title,
                textAlign: TextAlign.center,
                style: Theme.of(ctx).textTheme.titleLarge,
              ),
              Text(
                t.artist,
                textAlign: TextAlign.center,
                style: Theme.of(ctx).textTheme.bodyLarge,
              ),
              const SizedBox(height: 16),
              const Divider(),
              for (final e in info.entries)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 6),
                  child: Row(
                    children: [
                      Expanded(child: Text(e.key)),
                      Flexible(
                        child: Align(
                          alignment: Alignment.centerRight,
                          child: SelectableText(
                            e.value,
                            textAlign: TextAlign.end,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              const SizedBox(height: 10),
              TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: const Text('Закрыть'),
              ),
            ],
          ),
        ),
      ),
    );
  }

  bool playing = false, busy = false;
  bool cachedOnly = false, saved = false, saving = false, seekable = false;
  int position = 0, duration = 0, progress = -1;
  int buffered = 0, total = 0, bytes = 0, failed = 0, missing = 0, reason = 0;
  Set<int> local = {};
  Set<int> unavailable = {};
  bool batch = false, showBatch = false, checking = false;
  Timer? batchTimer;
  double? dragging;
  final listScroll = ScrollController();
  final downloads = <int, int>{};
  int? pendingScroll;
  double get rowHeight {
    final scale = MediaQuery.textScalerOf(context);
    final dpr = MediaQuery.devicePixelRatioOf(context);
    final height = (scale.scale(16) * 1.3 + scale.scale(14) * 1.3 + 25).clamp(
      76.0,
      double.infinity,
    );
    return (height * dpr).ceil() / dpr;
  }

  void cacheRow(int number, int percent, bool mayScroll) {
    if (!mounted) return;
    final starting = percent == -1 && !downloads.containsKey(number);
    setState(() {
      if (percent < -1) {
        downloads.remove(number);
        if (percent == -2) local.add(number);
      } else {
        downloads[number] = percent;
      }
    });
    if (!starting ||
        !mayScroll ||
        playing ||
        cachedOnly ||
        search.text.isNotEmpty) {
      return;
    }
    // Coalesce simultaneous starts. Progress and completion never move the list.
    pendingScroll = number;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || pendingScroll != number) return;
      pendingScroll = null;
      if (playing ||
          cachedOnly ||
          !downloads.containsKey(number) ||
          !listScroll.hasClients ||
          ModalRoute.of(context)?.isCurrent != true) {
        return;
      }
      final indices = <int>[];
      for (var i = 0; i < tracks.length; i++) {
        if (downloads.containsKey(tracks[i].index)) indices.add(i);
      }
      final focus = tracks.indexWhere((t) => t.index == number);
      if (focus < 0 || indices.isEmpty) return;
      final pos = listScroll.position;
      final height = rowHeight;
      final viewport = pos.viewportDimension;
      var top = indices.first * height;
      var bottom = (indices.last + 1) * height;
      if (bottom - top > viewport) {
        top = focus * height;
        bottom = top + height;
      }
      if (pos.pixels <= top && pos.pixels + viewport >= bottom) return;
      final target = ((top + bottom - viewport) / 2)
          .clamp(0.0, pos.maxScrollExtent)
          .toDouble();
      listScroll.animateTo(
        target,
        duration: const Duration(milliseconds: 270),
        curve: Curves.easeOutCubic,
      );
    });
  }

  Future<void> refreshCache() async {
    if (checking) return;
    checking = true;
    try {
      final data = await mediaChannel.invokeListMethod<int>('cacheInfo');
      if (!mounted || data == null) return;
      setState(() {
        total = data[0];
        bytes = data[2];
        batch = data[3] == 1;
        failed = data[4];
        missing = data[5];
        reason = data[6];
        local = data.skip(7).toSet();
        if (!cachedOnly && current >= 0 && current < tracks.length) {
          saved = local.contains(tracks[current].index);
        }
      });
      if (!batch) batchTimer?.cancel();
    } on PlatformException {
      message('Не удалось получить информацию о кеше');
    } finally {
      checking = false;
    }
  }

  Future<void> saveAll() => run(() async {
    await mediaChannel.invokeMethod<void>('saveAll');
    if (!mounted) return;
    setState(() {
      batch = true;
      showBatch = true;
      failed = 0;
      missing = 0;
      reason = 0;
    });
    batchTimer?.cancel();
    batchTimer = Timer.periodic(
      const Duration(seconds: 1),
      (_) => refreshCache(),
    );
    await refreshCache();
  });

  Future<void> stats() async {
    await refreshCache();
    final covers = await mediaChannel.invokeListMethod<int>('coverStats');
    final onlyLocal = total == 0 && covers != null && covers[1] > 0;
    final summary = onlyLocal
        ? 'Библиотека не загружена\nСохранено · ${covers[1]}'
        : 'Треков в библиотеке · $total\nСохранено · ${local.length}';
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Статистика'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                '$summary\nКеш · ${(bytes / 1000000).toStringAsFixed(1)} МБ',
                style: const TextStyle(height: 1.6),
              ),
              if (covers != null) ...[
                const Divider(height: 26),
                Text(
                  'Обложки доступны · ${covers[0]} из ${covers[1]}',
                  style: Theme.of(ctx).textTheme.titleSmall,
                ),
                const SizedBox(height: 6),
                Text(
                  'Не проверено · ${covers[2]}\nОшибок загрузки · ${covers[3]}\nБез ссылки · ${covers[4]}',
                  style: Theme.of(ctx).textTheme.bodyMedium
                      ?.copyWith(height: 1.5),
                ),
              ],
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('Закрыть'),
          ),
        ],
      ),
    );
  }

  Widget batchStatus() {
    final done = local.length + failed + missing;
    final label = reason == 2
        ? 'Мало места'
        : reason == 1
        ? (batch ? 'Останавливаю' : 'Остановлено')
        : batch
        ? 'Обработано'
        : 'Завершено';
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        LinearProgressIndicator(
          value: total == 0 ? null : (done / total).clamp(0.0, 1.0),
        ),
        Padding(
          padding: const EdgeInsets.only(left: 16),
          child: Row(
            children: [
              Expanded(
                child: Text(
                  '$label · $done из $total\nСохранено ${local.length} · нет источника $missing · ошибок $failed',
                ),
              ),
              IconButton(
                tooltip: batch ? 'Остановить после текущих загрузок' : 'Скрыть',
                icon: Icon(batch ? Icons.stop_circle_outlined : Icons.close),
                onPressed: batch
                    ? (reason == 0
                          ? () => mediaChannel.invokeMethod<void>('stopBatch')
                          : null)
                    : () => setState(() => showBatch = false),
              ),
            ],
          ),
        ),
      ],
    );
  }

  String status = '';
  Timer? timer;
  WebViewController? login;
  void message(String s) {
    if (mounted) setState(() => status = s);
  }

  @override
  void initState() {
    super.initState();
    mediaChannel.setMethodCallHandler((call) async {
      if (call.method == 'fileProgress' && mounted) {
        setState(() => exportPercent = call.arguments as int);
        return;
      }
      if (call.method == 'sourceStatus') {
        final args = call.arguments as List;
        if (mounted) {
          setState(() {
            if (args[1] == true) {
              unavailable.add(args[0] as int);
            } else {
              unavailable.remove(args[0]);
            }
          });
        }
        return;
      }
      if (call.method == 'cacheRow') {
        final args = call.arguments as List;
        cacheRow(args[0] as int, args[1] as int, args[2] as bool);
        return;
      }
      if (call.method == 'resuming') {
        if (mounted) await monitor();
        return;
      }
      if (call.method == 'queueStopped') {
        timer?.cancel();
        if (mounted) {
          setState(() {
            current = -1;
            playing = false;
            dragging = null;
            status = 'Воспроизведение остановлено. Нет доступного потока.';
          });
        }
        return;
      }
      if (current < 0 || (busy && !starting)) return;
      switch (call.method) {
        case "next":
          await control(1);
        case "previous":
          await control(-1);
        case "play":
          if (!playing) await control();
        case "pause":
          if (playing) await control();
      }
    });
    unawaited(restore());
  }

  bool starting = false;
  int? lastAdvance;

  Future<void> restore() async {
    try {
      final json = await mediaChannel.invokeMethod<String>('restore');
      if (!mounted) return;
      if (json != null) setState(() => setLibrary(decodeTracks(json)));
      // Start the cached source before waiting for network or cache statistics.
      final resumed =
          resumeEnabled.value &&
          await mediaChannel.invokeMethod<bool>('resume') == true;
      if (!mounted) return;
      if (resumed) {
        final savedRows = await mediaChannel.invokeMethod<String>('resumeRows');
        if (!mounted) return;
        if (savedRows != null) {
          setState(() {
            setCached(decodeTracks(savedRows));
            cachedOnly = true;
          });
        }
        unawaited(monitor());
      }
      if (json != null) {
        starting = true;
        try {
          await sync(startup: true);
        } finally {
          starting = false;
          if (mounted) await refreshCache();
        }
      }
    } catch (_) {
      message('Не удалось восстановить список');
    }
  }

  void followQueue(int index) {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || current != index || !listScroll.hasClients) return;
      final row = visibleRows.indexOf(index);
      if (row < 0) return;
      final pos = listScroll.position;
      final top = row * rowHeight;
      final bottom = top + rowHeight;
      final double target;
      if (top < pos.pixels) {
        target = top;
      } else if (bottom > pos.pixels + pos.viewportDimension) {
        target = bottom - pos.viewportDimension;
      } else {
        return;
      }
      listScroll.animateTo(
        target.clamp(0.0, pos.maxScrollExtent).toDouble(),
        duration: const Duration(milliseconds: 240),
        curve: Curves.easeOutCubic,
      );
    });
  }

  @override
  void dispose() {
    mediaChannel.setMethodCallHandler(null);
    timer?.cancel();
    batchTimer?.cancel();
    pages.dispose();
    search.dispose();
    listScroll.dispose();
    super.dispose();
  }

  Future<void> run(Future<void> Function() action) async {
    if (busy) return;
    setState(() {
      busy = true;
      status = '';
    });
    try {
      await action();
    } on PlatformException catch (e) {
      message(switch (e.code) {
        'NO_LIBRARY' => 'Сначала загрузите библиотеку ВК.',
        'BUSY' => 'Дождитесь окончания загрузки.',
        'CACHE_ERROR' => 'Ошибка кеша. Проверьте свободное место и журнал.',
        'SESSION' => 'ВК не подтвердил вход. Войдите и нажмите «Загрузить».',
        'INCOMPLETE' => 'Пришла только часть записей. Повторите обновление.',
        'FORMAT' => 'Изменился ответ ВК. Отправьте журнал.',
        'STALE' =>
          'Открыт сохранённый список. Обновите его для воспроизведения.',
        'NO_SOURCE' =>
          'Для этой записи не найден адрес потока. Откройте журнал.',
        'UNRESOLVED' =>
          'Не удалось подтвердить аудиопоток. Подробности в журнале.',
        'NETWORK' || 'TIMEOUT' => 'Ошибка сети. Повторите запрос.',
        _ => 'Не удалось выполнить действие. Откройте журнал.',
      });
    } catch (_) {
      message('Ошибка приложения. Откройте журнал.');
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> authorize({bool desktop = false}) => run(() async {
    await mediaChannel.invokeMethod<void>('event', 0);
    final c = WebViewController();
    if (desktop) {
      final android = c.platform;
      if (android is AndroidWebViewController) {
        await android.setUseWideViewPort(true);
      }
      await c.setUserAgent(
        'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 '
        '(KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36',
      );
    }
    await c.setJavaScriptMode(JavaScriptMode.unrestricted);
    await c.setNavigationDelegate(
      NavigationDelegate(
        onNavigationRequest: (r) {
          if (!r.isMainFrame || allowed(Uri.parse(r.url))) {
            return NavigationDecision.navigate;
          }
          message('Переход за пределы ВК заблокирован.');
          return NavigationDecision.prevent;
        },
        onWebResourceError: (e) {
          if (e.isForMainFrame == true && login == c) {
            unawaited(mediaChannel.invokeMethod<void>('event', 1));
            message('Ошибка страницы входа. Проверьте сеть.');
          }
        },
      ),
    );
    if (!mounted) return;
    setState(() => login = c);
    await c.loadRequest(
      Uri.parse(desktop ? 'https://vk.com/' : 'https://vk.com/login'),
    );
  });
  Future<void> sync({bool startup = false}) => run(() async {
    message('Получаю библиотеку ВК…');
    final result = await mediaChannel.invokeMethod<String>('sync', startup);
    final rows = decodeTracks(result!);
    final missingStreams = await mediaChannel.invokeListMethod<int>(
      'unavailable',
    );
    if (!mounted) return;
    final cached = startup
        ? await mediaChannel.invokeMethod<String>('resumeRows')
        : null;
    if (!mounted) return;
    if (login != null) await login!.loadHtmlString('<html></html>');
    setState(() {
      login = null;
      cachedOnly = cached != null;
      revision++;
      setLibrary(rows);
      if (cached != null) setCached(decodeTracks(cached));
      if (!startup || current >= tracks.length) {
        current = -1;
        playing = false;
      }
      unavailable = missingStreams?.toSet() ?? {};
      status = rows.isEmpty ? 'Библиотека пуста' : '';
    });
    timer?.cancel();
    showBatch = false;
    if (startup) {
      await poll();
      if (mounted && current >= 0) await monitor();
    } else {
      await refreshCache();
    }
  });
  Future<void> logout() => run(() async {
    timer?.cancel();
    await mediaChannel.invokeMethod<void>('logout');
    await login?.clearLocalStorage();
    await WebViewCookieManager().clearCookies();
    if (mounted) {
      setState(() {
        cachedOnly = false;
        search.clear();
        searching = false;
        setLibrary([]);
        showBatch = false;
        unavailable.clear();
        local = {};
        total = 0;
        login = null;
        current = -1;
        playing = false;
      });
    }
  });
  Future<void> poll() async {
    try {
      final state = await mediaChannel.invokeListMethod<int>('state');
      if (!mounted || state == null || state[0] >= tracks.length) return;
      final advance = state.length > 9 ? state[9] : 0;
      final follow =
          lastAdvance != null && lastAdvance != advance && state[0] >= 0;
      lastAdvance = advance;
      if (state[2] != 0) {
        timer?.cancel();
        message(
          'Ошибка ExoPlayer ${state[2]}. Обновите список или отправьте журнал.',
        );
      }
      setState(() {
        if (current != state[0]) dragging = null;
        current = state[0];
        playing = state[1] == 1;
        artDirection = state.length > 12 ? state[12] : 1;
        previousArt = !playing && state.length > 11 ? state[10] : -1;
        nextArt = !playing && state.length > 11 ? state[11] : -1;
        position = state[3];
        duration = state[4];
        seekable = state[5] == 1 && duration > 0;
        saved =
            state[6] == 1 ||
            (current >= 0 &&
                (cachedRows.contains(current) ||
                    local.contains(tracks[current].index)));
        progress = state[7];
        buffered = state.length > 8 ? state[8] : 0;
      });
      if (follow) followQueue(current);
    } on PlatformException {
      timer?.cancel();
      message('Ошибка связи с плеером');
    }
  }

  Future<void> select(int? i) => run(() async {
    if (i == null || i < 0 || i >= tracks.length) return;
    try {
      await mediaChannel.invokeMethod<void>('select', i);
    } on PlatformException catch (e) {
      if (!cachedOnly && (e.code == 'NO_SOURCE' || e.code == 'UNRESOLVED')) {
        unavailable.add(tracks[i].index);
      }
      rethrow;
    }
    await monitor();
  });
  Future<void> monitor() async {
    if (!mounted) return;
    timer?.cancel();
    timer = Timer.periodic(const Duration(milliseconds: 500), (_) => poll());
    await poll();
  }

  Future<void> control([int? direction, bool swipe = false]) async {
    if (busy && !starting) return;
    try {
      if (direction == null) {
        await mediaChannel.invokeMethod<void>('toggle');
      } else {
        await mediaChannel.invokeMethod<void>(
          swipe ? 'swipe' : 'step',
          direction,
        );
      }
      await monitor();
    } on PlatformException {
      message('Ошибка связи с плеером');
    }
  }

  Future<void> offline() => run(() async {
    final rows = decodeTracks(
      (await mediaChannel.invokeMethod<String>('cached', !cachedOnly))!,
    );
    if (!mounted) return;
    if (!cachedOnly && rows.isEmpty) {
      message('Кеш пуст. Для сохранения нажмите стрелку в плеере.');
      return;
    }
    setState(() {
      if (!cachedOnly) setCached(rows);
      cachedOnly = !cachedOnly;
      revision++;
    });
  });

  Future<void> clearCache() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Удалить все скачанные треки?'),
        content: const Text('Записи останутся в библиотеке ВК.'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Отмена'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Удалить'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    await run(() async {
      await mediaChannel.invokeMethod<void>('clearCache');
      final rows = decodeTracks(
        (await mediaChannel.invokeMethod<String>('cached', false))!,
      );
      timer?.cancel();
      if (mounted) {
        setState(() {
          revision++;
          setLibrary(rows);
          cachedOnly = false;
          current = -1;
          playing = false;
          showBatch = false;
          local = {};
          bytes = 0;
          status = 'Кеш очищен';
        });
      }
    });
  }

  Future<void> saveTrack() async {
    final number = tracks[current].index;
    setState(() {
      saving = true;
      progress = 0;
      status = '';
    });
    try {
      await mediaChannel.invokeMethod<void>('save', current);
      if (!mounted) return;
      await poll();
      await refreshCache();
      if (mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text('Трек №$number сохранён')));
      }
    } on PlatformException {
      message(
        'Не удалось сохранить трек №$number. Проверьте место на устройстве.',
      );
    } finally {
      if (mounted) setState(() => saving = false);
    }
  }

  String clock(int ms) =>
      '${ms ~/ 60000}:${(ms ~/ 1000 % 60).toString().padLeft(2, '0')}';
  Widget positionSlider() => Slider(
    key: ValueKey(current),
    secondaryActiveColor: const Color(0xFF479DF5),
    secondaryTrackValue: duration <= 0
        ? 0.0
        : saved
        ? duration.toDouble()
        : buffered.clamp(0, duration).toDouble(),
    semanticFormatterCallback: (v) => clock(v.round()),
    max: duration > 0 ? duration.toDouble() : 1,
    value: (dragging ?? position.toDouble())
        .clamp(0.0, duration > 0 ? duration.toDouble() : 1.0)
        .toDouble(),
    onChanged: seekable && (!busy || starting)
        ? (v) => setState(() => dragging = v)
        : null,
    onChangeEnd: seekable && (!busy || starting) ? seek : null,
  );

  Future<void> seek(double value) async {
    final index = current;
    try {
      await mediaChannel.invokeMethod<void>('seek', [index, value.round()]);
      if (mounted && current == index) setState(() => position = value.round());
    } on PlatformException {
      message('Перемотка пока недоступна');
    } finally {
      if (mounted) setState(() => dragging = null);
    }
  }

  Future<void> logs() async {
    final text = await mediaChannel.invokeMethod<String>('journal');
    if (!mounted) return;
    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (ctx) => Scaffold(
          appBar: AppBar(
            title: const Text('Журнал'),
            actions: [
              IconButton(
                tooltip: 'Очистить журнал',
                icon: const Icon(Icons.delete_outline),
                onPressed: () async {
                  await mediaChannel.invokeMethod<void>('clearJournal');
                  if (ctx.mounted) Navigator.pop(ctx);
                },
              ),
            ],
          ),
          body: SafeArea(
            child: Column(
              children: [
                const Padding(
                  padding: EdgeInsets.all(12),
                  child: Text(
                    'Время UTC, версии, номера позиций, счётчики и коды ошибок. Перед отправкой проверьте текст.',
                  ),
                ),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                  children: [
                    for (final share in [false, true])
                      FilledButton.tonalIcon(
                        icon: Icon(share ? Icons.share : Icons.save_alt),
                        onPressed: () async {
                          try {
                            await mediaChannel.invokeMethod<void>(
                              'export',
                              share,
                            );
                          } on PlatformException {
                            if (ctx.mounted) {
                              ScaffoldMessenger.of(ctx).showSnackBar(
                                const SnackBar(
                                  content: Text('Ошибка экспорта'),
                                ),
                              );
                            }
                          }
                        },
                        label: Text(share ? 'Поделиться' : 'Сохранить TXT'),
                      ),
                  ],
                ),
                Expanded(
                  child: SingleChildScrollView(
                    padding: const EdgeInsets.all(14),
                    child: SelectableText(
                      text ?? '',
                      style: const TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 12,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  PopupMenuItem<String> menuItem(
    String value,
    IconData icon,
    String label, {
    bool enabled = true,
  }) {
    return PopupMenuItem<String>(
      value: value,
      enabled: enabled,
      child: Row(
        children: [
          Icon(
            icon,
            size: 22,
            color: enabled
                ? Theme.of(context).colorScheme.onSurface
                : Theme.of(context).disabledColor,
          ),
          const SizedBox(width: 12),
          Flexible(child: Text(label)),
        ],
      ),
    );
  }

  Widget statusBanner(String text) {
    void close() {
      if (status == text) setState(() => status = '');
    }

    return Dismissible(
      key: ValueKey(text),
      direction: DismissDirection.horizontal,
      onDismissed: (_) => close(),
      child: Padding(
        padding: const EdgeInsets.only(left: 12, right: 4, top: 4, bottom: 4),
        child: Row(
          children: [
            Expanded(child: Text(text)),
            IconButton(
              tooltip: 'Закрыть сообщение',
              onPressed: close,
              icon: const Icon(Icons.close),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final c = login;
    final rows = visibleRows;
    final active = current >= 0 && current < tracks.length;
    final library = Scaffold(
      appBar: AppBar(
        title: Text(
          c != null
              ? 'Вход в ВК'
              : cachedOnly
              ? 'Сохранённые'
              : 'Моя музыка',
        ),
        actions: [
          if (c == null && sourceCount > 0)
            IconButton(
              tooltip: 'Поиск',
              icon: Icon(searching ? Icons.search_off : Icons.search),
              onPressed: () => setState(() {
                searching = !searching;
                search.clear();
              }),
            ),
          if (kDebugMode)
            IconButton(
              tooltip: 'Журнал',
              icon: const Icon(Icons.article_outlined),
              onPressed: logs,
            ),
          if (c == null)
            IconButton(
              tooltip: cachedOnly ? 'Все треки' : 'Кеш ВК',
              icon: Icon(
                cachedOnly
                    ? Icons.library_music_outlined
                    : Icons.offline_pin_outlined,
              ),
              onPressed: busy || batch ? null : () => offline(),
            ),
          if (c != null)
            IconButton(
              tooltip: 'Закрыть',
              icon: const Icon(Icons.close),
              onPressed: busy ? null : () => setState(() => login = null),
            ),
          if (c == null)
            PopupMenuButton<String>(
              enabled: !busy,
              onSelected: (choice) {
                if (choice == 'settings') {
                  Navigator.of(context).push(
                    MaterialPageRoute<void>(
                      builder: (_) => const SettingsScreen(),
                    ),
                  );
                }
                if (choice == 'stats') stats();
                if (choice == 'exportLibrary') {
                  run(() => mediaChannel.invokeMethod<void>('exportLibrary'));
                }
                if (choice == 'clear') clearCache();
                if (choice == 'login') authorize();
                if (choice == 'desktop') authorize(desktop: true);
                if (choice == 'logout') logout();
              },
              itemBuilder: (_) => [
                menuItem('settings', Icons.settings_outlined, 'Настройки'),
                menuItem(
                  'exportLibrary',
                  Icons.description_outlined,
                  'Сохранить список TXT',
                ),
                menuItem('stats', Icons.bar_chart_rounded, 'Статистика'),
                if (cachedOnly)
                  menuItem(
                    'clear',
                    Icons.delete_outline,
                    'Очистить кеш',
                    enabled: !saving && !batch,
                  ),
                menuItem(
                  'login',
                  Icons.login,
                  'Войти через ВК',
                  enabled: !batch,
                ),
                menuItem(
                  'desktop',
                  Icons.computer,
                  'Вход для компьютера',
                  enabled: !batch,
                ),
                menuItem('logout', Icons.logout, 'Выйти на устройстве'),
              ],
            ),
        ],
      ),
      body: SafeArea(
        child: Column(
          children: [
            if (busy) const LinearProgressIndicator(),
            if (showBatch) batchStatus(),
            if (saving)
              LinearProgressIndicator(
                value: progress > 0 ? progress / 100 : null,
              ),
            if (status.isNotEmpty) statusBanner(status),
            if (c != null) ...[
              FilledButton(
                onPressed: busy ? null : sync,
                child: const Text('После входа · Загрузить'),
              ),
              Expanded(child: WebViewWidget(controller: c)),
            ] else ...[
              if (sourceCount == 0)
                Expanded(
                  child: Center(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        FilledButton(
                          onPressed: busy ? null : sync,
                          child: const Text('Загрузить мою музыку'),
                        ),
                        TextButton.icon(
                          onPressed: busy
                              ? null
                              : () => authorize(desktop: true),
                          icon: const Icon(Icons.computer),
                          label: const Text('Вход для компьютера'),
                        ),
                        TextButton(
                          onPressed: busy ? null : authorize,
                          child: const Text('Войти через ВК'),
                        ),
                        TextButton(
                          onPressed: busy
                              ? null
                              : () => run(
                                  () => mediaChannel.invokeMethod<void>(
                                    'nativePlayer',
                                  ),
                                ),
                          child: const Text('Тест MP3 с Mac'),
                        ),
                      ],
                    ),
                  ),
                )
              else ...[
                ListTile(
                  title: Text('Треков · ${rows.length}'),
                  contentPadding: const EdgeInsets.symmetric(horizontal: 12),
                  trailing: cachedOnly
                      ? TextButton(
                          onPressed: busy ? null : offline,
                          child: const Text('Все треки'),
                        )
                      : Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            TextButton.icon(
                              onPressed: busy || saving || batch
                                  ? null
                                  : saveAll,
                              icon: const Icon(Icons.download),
                              label: const Text('Сохранить все'),
                            ),
                            IconButton(
                              tooltip: 'Обновить',
                              onPressed: busy || batch ? null : sync,
                              icon: const Icon(Icons.refresh),
                            ),
                          ],
                        ),
                ),
                if (searching)
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 12),
                    child: TextField(
                      controller: search,
                      autofocus: pages.hasClients && pages.page == 0,
                      onChanged: (_) => setState(() {}),
                      decoration: InputDecoration(
                        hintText: 'Название или исполнитель',
                        suffixIcon: IconButton(
                          tooltip: 'Очистить поиск',
                          onPressed: () => setState(search.clear),
                          icon: const Icon(Icons.close),
                        ),
                      ),
                    ),
                  ),
                if (rows.isEmpty)
                  const Expanded(
                    child: Center(child: Text('Ничего не найдено')),
                  )
                else
                  Expanded(
                    key: const ValueKey('libraryViewport'),
                    child: ListView.builder(
                      key: const PageStorageKey('libraryTracks'),
                      controller: listScroll,
                      itemExtent: rowHeight,
                      itemCount: rows.length,
                      itemBuilder: (_, row) {
                        final i = rows[row];
                        final t = tracks[i];
                        final percent = cachedOnly ? null : downloads[t.index];
                        final theme = Theme.of(context);
                        final colors = theme.colorScheme;
                        final selected = i == current;
                        final noStream =
                            !cachedOnly &&
                            !local.contains(t.index) &&
                            unavailable.contains(t.index);
                        final side =
                            rowHeight -
                            1 / MediaQuery.devicePixelRatioOf(context);
                        final muted = colors.onSurfaceVariant;
                        return Stack(
                          fit: StackFit.expand,
                          children: [
                            Material(
                              color: selected
                                  ? colors.primaryContainer.withValues(
                                      alpha: .50,
                                    )
                                  : Colors.transparent,
                              child: InkWell(
                                onTap: busy ? null : () => select(i),
                                onLongPress: () => details(i),
                                child: Semantics(
                                  selected: selected,
                                  child: Row(
                                    children: [
                                      Align(
                                        alignment: Alignment.topLeft,
                                        child: Opacity(
                                          opacity: noStream ? 0.42 : 1,
                                          child: art(i, side, square: true),
                                        ),
                                      ),
                                      const SizedBox(width: 12),
                                      Expanded(
                                        child: Column(
                                          mainAxisSize: MainAxisSize.min,
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            Text(
                                              t.title,
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(
                                                fontWeight: FontWeight.w600,
                                                fontSize: 16,
                                                height: 1.3,
                                                color: selected
                                                    ? colors.primary
                                                    : colors.onSurface,
                                              ),
                                            ),
                                            const SizedBox(height: 3),
                                            Text(
                                              t.artist,
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(
                                                fontSize: 14,
                                                height: 1.3,
                                                color: muted,
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                      const SizedBox(width: 6),
                                      if (cachedOnly || local.contains(t.index))
                                        Padding(
                                          padding: const EdgeInsets.only(
                                            right: 8,
                                          ),
                                          child: Icon(
                                            Icons.check,
                                            size: 16,
                                            color: muted,
                                            semanticLabel: 'В кеше',
                                          ),
                                        )
                                      else if (noStream)
                                        const Padding(
                                          padding: EdgeInsets.only(right: 8),
                                          child: Tooltip(
                                            message: "Нет доступного потока",
                                            child: Icon(
                                              Icons.close,
                                              size: 19,
                                              color: Color(0xffffbd24),
                                              semanticLabel: "Нет потока",
                                            ),
                                          ),
                                        )
                                      else if (percent != null && percent >= 0)
                                        Padding(
                                          padding: const EdgeInsets.only(
                                            right: 8,
                                          ),
                                          child: Text(
                                            '$percent%',
                                            style: TextStyle(
                                              fontSize: 12,
                                              color: colors.primary,
                                            ),
                                          ),
                                        ),
                                      Column(
                                        mainAxisSize: MainAxisSize.min,
                                        crossAxisAlignment:
                                            CrossAxisAlignment.end,
                                        children: [
                                          Text(
                                            '#${t.index}',
                                            style: TextStyle(
                                              fontSize: 13,
                                              height: 1.3,
                                              fontWeight: FontWeight.w600,
                                              color: selected
                                                  ? colors.primary
                                                  : muted,
                                            ),
                                          ),
                                          const SizedBox(height: 4),
                                          Text(
                                            t.duration.isEmpty
                                                ? '—'
                                                : t.duration,
                                            style: TextStyle(
                                              fontSize: 13,
                                              height: 1.3,
                                              color: muted,
                                            ),
                                          ),
                                        ],
                                      ),
                                      const SizedBox(width: 12),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                            if (percent != null)
                              Positioned(
                                left: side + 12,
                                right: 12,
                                bottom: 3,
                                child: IgnorePointer(
                                  child: LinearProgressIndicator(
                                    key: ValueKey('cache-${t.index}'),
                                    semanticsLabel:
                                        'Сохранение трека №${t.index}',
                                    value: percent < 0 ? null : percent / 100,
                                    minHeight: 4,
                                    borderRadius: BorderRadius.circular(2),
                                  ),
                                ),
                              ),
                          ],
                        );
                      },
                    ),
                  ),
              ],
              if (active)
                Material(
                  color: Theme.of(context).colorScheme.surfaceContainerHigh,
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 14),
                        child: Row(
                          children: [
                            Text(clock(dragging?.round() ?? position)),
                            Expanded(child: positionSlider()),
                            Text(clock(duration)),
                          ],
                        ),
                      ),
                      Row(
                        children: [
                          const SizedBox(width: 8),
                          Tooltip(
                            message: 'Показать в списке',
                            child: InkWell(
                              onTap: reveal,
                              child: Padding(
                                padding: const EdgeInsets.symmetric(
                                  vertical: 6,
                                ),
                                child: art(current, 36),
                              ),
                            ),
                          ),
                          const SizedBox(width: 6),
                          Expanded(
                            child: InkWell(
                              onTap: () => details(current),
                              child: Text(
                                '${tracks[current].index} · ${tracks[current].title}',
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ),
                          IconButton(
                            tooltip: const [
                              'По кругу',
                              'В случайном порядке',
                              'Повторять трек',
                            ][playbackMode],
                            onPressed: mode,
                            icon: Icon(
                              const [
                                Icons.repeat,
                                Icons.shuffle,
                                Icons.repeat_one,
                              ][playbackMode],
                            ),
                          ),
                          IconButton(
                            tooltip: saved
                                ? 'Сохранено'
                                : saving
                                ? 'Сохраняю'
                                : 'Сохранить',
                            onPressed: batch || busy || saved || saving
                                ? null
                                : saveTrack,
                            icon: Icon(
                              saved
                                  ? Icons.offline_pin
                                  : saving
                                  ? Icons.downloading
                                  : Icons.download_outlined,
                            ),
                          ),
                          IconButton(
                            tooltip: 'Предыдущий',
                            onPressed: () => control(-1),
                            icon: const Icon(Icons.skip_previous),
                          ),
                          IconButton(
                            tooltip: playing ? 'Пауза' : 'Играть',
                            onPressed: () => control(),
                            icon: Icon(
                              playing ? Icons.pause : Icons.play_arrow,
                            ),
                          ),
                          IconButton(
                            tooltip: 'Следующий',
                            onPressed: () => control(1),
                            icon: const Icon(Icons.skip_next),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
            ],
          ],
        ),
      ),
    );
    return PopScope(
      canPop: !showingPlayer,
      onPopInvokedWithResult: (popped, _) {
        if (!popped && showingPlayer) openPage(0);
      },
      child: PageView(
        controller: pages,
        physics: c == null ? null : const NeverScrollableScrollPhysics(),
        onPageChanged: (page) {
          FocusScope.of(context).unfocus();
          setState(() => showingPlayer = page == 1);
        },
        children: [
          library,
          Builder(builder: (_) => fullPlayer(active)),
        ],
      ),
    );
  }

  Future<void> exportTrack() async {
    if (exporting) return;
    setState(() {
      exporting = true;
      exportPercent = null;
    });
    try {
      final name = await mediaChannel.invokeMethod<String>(
        'downloadFile',
        current,
      );
      if (mounted && name != null) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text('Загрузки · $name')));
      }
    } on PlatformException catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text(e.message ?? 'Не удалось скачать трек')),
        );
      }
    } finally {
      if (mounted) setState(() => exporting = false);
    }
  }

  final _artwork = <(int, int, String), Future<List<dynamic>?>>{};

  Future<List<dynamic>?> playerImage(int i) => _artwork.putIfAbsent((
    revision,
    i,
    tracks[i].id,
  ), () => mediaChannel.invokeListMethod<dynamic>('cover', [i, true]));

  Widget artworkStrip(double width, double edge) {
    final neighbors = [previousArt, nextArt];
    final paused = neighbors.every(
      (i) => i >= 0 && i < tracks.length && i != current,
    );
    final size = paused ? edge * .83 : edge;
    const motion = Duration(milliseconds: 320);
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onHorizontalDragStart: (_) => artDrag = 0,
      onHorizontalDragUpdate: (details) => artDrag += details.delta.dx,
      onHorizontalDragEnd: (details) {
        final velocity = details.primaryVelocity ?? 0;
        if (artDrag.abs() < 40 && velocity.abs() < 400) return;
        final delta = velocity.abs() >= 400 ? velocity : artDrag;
        control(delta < 0 ? 1 : -1, true);
      },
      child: SizedBox(
        width: width,
        height: edge,
        child: paused
            ? Stack(
                children: [
                  for (final side in [-1, 1, 0])
                    positionedCover(
                      side: side,
                      index: side == 0
                          ? current
                          : side < 0
                          ? previousArt
                          : nextArt,
                      width: width,
                      size: size,
                      edge: edge,
                      motion: motion,
                    ),
                ],
              )
            : ClipRect(
                child: AnimatedSwitcher(
                  duration: motion,
                  switchInCurve: Curves.easeInOut,
                  switchOutCurve: Curves.easeInOut,
                  transitionBuilder: (child, animation) => AnimatedBuilder(
                    animation: animation,
                    child: child,
                    builder: (_, art) {
                      final sign = animation.status == AnimationStatus.reverse
                          ? -1
                          : 1;
                      return FractionalTranslation(
                        translation: Offset(
                          sign * artDirection * (1 - animation.value),
                          0,
                        ),
                        child: art,
                      );
                    },
                  ),
                  child: playerCover(current, size, true),
                ),
              ),
      ),
    );
  }

  Widget playerCover(int index, double size, bool center) => TrackArt(
    key: ValueKey((revision, index, tracks[index].id)),
    index: index,
    size: size,
    source: playerImage(index),
    onChanged: center ? () => setState(() => revision++) : null,
  );

  Widget positionedCover({
    required int side,
    required int index,
    required double width,
    required double size,
    required double edge,
    required Duration motion,
  }) {
    final center = side == 0;
    final left = (width - size) / 2;
    final gap = (left * .4).clamp(6.0, 12.0);
    final offset = center
        ? left
        : side < 0
        ? left - gap - size
        : width - left + gap;
    final duplicate = previousArt == nextArt && side == 1;
    return AnimatedPositioned(
      key: ValueKey((index, duplicate)),
      duration: motion,
      curve: Curves.easeOutCubic,
      left: offset,
      top: (edge - size) / 2,
      width: size,
      height: size,
      child: IgnorePointer(
        ignoring: !center,
        child: TweenAnimationBuilder<double>(
          tween: Tween(begin: 0.0, end: center ? 1.0 : .65),
          duration: motion,
          builder: (_, opacity, child) =>
              Opacity(opacity: opacity, child: child),
          child: playerCover(index, size, center),
        ),
      ),
    );
  }

  Widget fullPlayer(bool active) {
    final track = active ? tracks[current] : null;
    _artwork.removeWhere(
      (key, _) =>
          key.$1 != revision ||
          ![current, previousArt, nextArt].contains(key.$2),
    );
    final colors = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'К списку',
          icon: const Icon(Icons.arrow_back),
          onPressed: () => openPage(0),
        ),
        title: const Text('Сейчас играет'),
        actions: [
          if (active)
            FutureBuilder<List<dynamic>?>(
              key: ValueKey((revision, current, track!.id)),
              future: playerImage(current),
              builder: (context, snapshot) {
                if ((snapshot.data?[1] as int? ?? -1) < 0) {
                  return const SizedBox.shrink();
                }
                return IconButton(
                  tooltip: 'Об этой обложке',
                  icon: const Icon(Icons.more_horiz),
                  onPressed: () => showDialog<void>(
                    context: context,
                    builder: (ctx) => AlertDialog(
                      title: const Text('Обложка создана на устройстве'),
                      content: const Text(
                        'Исходную обложку найти не удалось. Чтобы создать другую, нажмите и удерживайте обложку, затем подтвердите смену.',
                      ),
                      actions: [
                        TextButton(
                          onPressed: () => Navigator.pop(ctx),
                          child: const Text('Понятно'),
                        ),
                      ],
                    ),
                  ),
                );
              },
            ),
        ],
        centerTitle: true,
      ),
      body: SafeArea(
        child: track == null
            ? const Center(child: Text('Выберите трек в списке'))
            : LayoutBuilder(
                builder: (context, box) {
                  final available = box.maxWidth - 32;
                  final playSize = (available * .38).clamp(80.0, 140.0);
                  final skipSize = ((available - playSize) / 2).clamp(
                    48.0,
                    112.0,
                  );
                  final edge = (box.maxHeight - playSize - 248)
                      .clamp(140.0, 520.0)
                      .clamp(0.0, box.maxWidth - 40);
                  final skipStyle = IconButton.styleFrom(
                    fixedSize: Size.square(skipSize),
                    shape: const RoundedRectangleBorder(),
                    padding: EdgeInsets.zero,
                    iconSize: skipSize * .76,
                    foregroundColor: colors.onSurface,
                  );
                  final secondaryStyle = IconButton.styleFrom(
                    fixedSize: const Size.square(48),
                    iconSize: 24,
                    foregroundColor: colors.onSurfaceVariant,
                  );
                  return SingleChildScrollView(
                    child: ConstrainedBox(
                      constraints: BoxConstraints(minHeight: box.maxHeight),
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(16, 12, 16, 24),
                        child: Column(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            artworkStrip(edge, edge),
                            Column(
                              children: [
                                const SizedBox(height: 16),
                                InkWell(
                                  onTap: () => details(current),
                                  child: Text(
                                    track.title,
                                    style: Theme.of(context)
                                        .textTheme
                                        .headlineSmall
                                        ?.copyWith(fontWeight: FontWeight.bold),
                                    textAlign: TextAlign.center,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                  ),
                                ),
                                Text(
                                  track.artist,
                                  style: TextStyle(
                                    color: colors.onSurfaceVariant,
                                    fontSize: 17,
                                  ),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                ),
                              ],
                            ),
                            Column(
                              children: [
                                Row(
                                  mainAxisAlignment:
                                      MainAxisAlignment.spaceBetween,
                                  children: [
                                    IconButton(
                                      tooltip: const [
                                        'По кругу',
                                        'В случайном порядке',
                                        'Повторять трек',
                                      ][playbackMode],
                                      style: secondaryStyle,
                                      onPressed: mode,
                                      icon: Icon(
                                        const [
                                          Icons.repeat,
                                          Icons.shuffle,
                                          Icons.repeat_one,
                                        ][playbackMode],
                                      ),
                                    ),
                                    IconButton(
                                      style: secondaryStyle,
                                      tooltip: exporting
                                          ? 'Отменить скачивание'
                                          : 'Скачать в Загрузки',
                                      onPressed: exporting
                                          ? () =>
                                                mediaChannel.invokeMethod<void>(
                                                  'cancelFile',
                                                )
                                          : exportTrack,
                                      icon: Icon(
                                        exporting
                                            ? Icons.cancel_outlined
                                            : Icons.file_download_outlined,
                                      ),
                                    ),
                                  ],
                                ),
                                positionSlider(),
                                Row(
                                  mainAxisAlignment:
                                      MainAxisAlignment.spaceBetween,
                                  children: [
                                    Text(clock(dragging?.round() ?? position)),
                                    Text(clock(duration)),
                                  ],
                                ),
                              ],
                            ),
                            Column(
                              children: [
                                const SizedBox(height: 14),
                                Row(
                                  mainAxisAlignment:
                                      MainAxisAlignment.spaceBetween,
                                  children: [
                                    _PlaybackButton(
                                      tooltip: 'Предыдущий',
                                      style: skipStyle,
                                      onPressed: () => control(-1),
                                      icon: const Icon(Icons.skip_previous),
                                    ),
                                    _PlaybackButton(
                                      tooltip: playing ? 'Пауза' : 'Играть',
                                      style: IconButton.styleFrom(
                                        fixedSize: Size.square(playSize),
                                        shape: const RoundedRectangleBorder(),
                                        foregroundColor: colors.primary,
                                        side: BorderSide(
                                          color: colors.primary,
                                          width: 4,
                                        ),
                                        padding: EdgeInsets.zero,
                                      ),
                                      onPressed: () => control(),
                                      icon: Icon(
                                        playing
                                            ? Icons.pause
                                            : Icons.play_arrow,
                                        size: playSize * .69,
                                      ),
                                    ),
                                    _PlaybackButton(
                                      tooltip: 'Следующий',
                                      style: skipStyle,
                                      onPressed: () => control(1),
                                      icon: const Icon(Icons.skip_next),
                                    ),
                                  ],
                                ),
                                if (exporting)
                                  LinearProgressIndicator(
                                    value: exportPercent == null
                                        ? null
                                        : exportPercent! / 100,
                                  ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  );
                },
              ),
      ),
    );
  }
}

class _PlaybackButton extends StatefulWidget {
  const _PlaybackButton({
    required this.tooltip,
    required this.style,
    required this.onPressed,
    required this.icon,
  });

  final String tooltip;
  final ButtonStyle style;
  final VoidCallback onPressed;
  final Icon icon;

  @override
  State<_PlaybackButton> createState() => _PlaybackButtonState();
}

class _PlaybackButtonState extends State<_PlaybackButton>
    with SingleTickerProviderStateMixin {
  late final controller = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 280),
  );
  static final bounce = TweenSequence<double>([
    for (final (from, to, weight) in const [
      (1.0, .93, 70.0),
      (.93, 1.025, 110.0),
      (1.025, 1.0, 100.0),
    ])
      TweenSequenceItem(
        tween: Tween(
          begin: from,
          end: to,
        ).chain(CurveTween(curve: Curves.easeInOut)),
        weight: weight,
      ),
  ]);

  @override
  void dispose() {
    controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final reduced = MediaQuery.disableAnimationsOf(context);
    return AnimatedBuilder(
      animation: controller,
      builder: (_, child) => Transform.scale(
        scale: reduced ? 1 : bounce.evaluate(controller),
        transformHitTests: false,
        child: child,
      ),
      child: IconButton(
        tooltip: widget.tooltip,
        style: widget.style,
        icon: widget.icon,
        onPressed: () {
          if (!reduced) controller.forward(from: 0);
          widget.onPressed();
        },
      ),
    );
  }
}

class TrackArt extends StatefulWidget {
  const TrackArt({
    required this.index,
    required this.size,
    this.square = false,
    this.onChanged,
    this.source,
    super.key,
  });
  final int index;
  final double size;
  final bool square;
  final Future<List<dynamic>?>? source;
  final VoidCallback? onChanged;
  @override
  State<TrackArt> createState() => _TrackArtState();
}

class _TrackArtState extends State<TrackArt> {
  late final image =
      widget.source ??
      mediaChannel.invokeListMethod<dynamic>('cover', [
        widget.index,
        widget.onChanged != null,
      ]);

  Future<void> regenerate(int style, String key) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Сменить обложку?'),
        content: Text(
          'Следующий стиль — ${const ['Хребты', 'Спектр', 'Мозаика'][style % 3]}.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Отмена'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Сгенерировать'),
          ),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    try {
      final changed = await mediaChannel.invokeMethod<bool>('regenerate', [
        key,
        style,
      ]);
      if (mounted && changed == true) widget.onChanged?.call();
    } on PlatformException {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Не удалось обновить обложку')),
        );
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final fallback = ColoredBox(
      color: colors.surfaceContainerHighest,
      child: Center(
        child: Icon(
          Icons.music_note_rounded,
          size: widget.size * .48,
          color: colors.onSurfaceVariant,
        ),
      ),
    );
    return SizedBox.square(
      dimension: widget.size,
      child: ClipRRect(
        borderRadius: widget.square
            ? BorderRadius.zero
            : BorderRadius.circular(widget.size * .15),
        child: FutureBuilder<List<dynamic>?>(
          future: image,
          builder: (context, snapshot) {
            final data = snapshot.data;
            if (data == null) return fallback;
            final cover = Image.memory(
              data[0] as Uint8List,
              fit: BoxFit.cover,
              excludeFromSemantics: true,
              errorBuilder: (_, error, stack) => fallback,
            );
            final style = data[1] as int;
            if (style < 0 || widget.onChanged == null) return cover;
            return GestureDetector(
              onLongPress: () => regenerate(style, data[2] as String),
              child: cover,
            );
          },
        ),
      ),
    );
  }
}
