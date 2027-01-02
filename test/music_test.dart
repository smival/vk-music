import 'dart:async';
import "dart:convert";

import 'package:vk_music/player.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:vk_music/tracks.dart';
import 'package:vk_music/main.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

void main() {
  test('Накопительные страницы сохраняют повторы на границе', () {
    final rows = decodeTracks(
      '[[1,"Z","B","1:07:03","7",""],[2,"Z","B","1:07:03","7",""],[3,"Z","C","","8",""]]',
    );
    expect(extendsSnapshot(rows.take(1).toList(), rows), isTrue);
    expect(extendsSnapshot(rows, rows), isTrue);
    expect(extendsSnapshot(rows, rows.take(2).toList()), isFalse);
    expect(extendsSnapshot(rows, [rows.first, rows.last]), isFalse);
    expect(extendsSnapshot(rows, [...rows.reversed]), isFalse);
  });
  test('Сохраняет индексы, порядок, повторы и пустую дату', () {
    final rows = decodeTracks(
      '[[1,"Z","B","","7",""],[2,"A","A","","2",""],[3,"Z","B","","7",""]]',
    );
    expect(rows.map((e) => e.id), ['7', '2', '7']);
    expect(rows.last.index, 3);
    expect(rows.first.added, isEmpty);
  });
  test('Навигация только по HTTPS внутри ВК', () {
    expect(allowed(Uri.parse('https://id.vk.com/')), isTrue);
    expect(allowed(Uri.parse('http://vk.com/')), isFalse);
    expect(allowed(Uri.parse('https://vk.com.example.org/')), isFalse);
  });
  testWidgets('Формат по умолчанию M4A, оба профиля MP3 сохраняются', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final saved = <int>[];
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      expect(call.method, 'downloadBitrate');
      saved.add(call.arguments as int);
      return call.arguments;
    });
    addTearDown(() {
      messenger.setMockMethodCallHandler(mediaChannel, null);
      downloadBitrate.value = 0;
    });
    await tester.pumpWidget(const MaterialApp(home: SettingsScreen()));
    expect(find.text('M4A (оригинал)'), findsOneWidget);
    for (final rate in [192, 320, 0]) {
      await tester.tap(find.text('Формат скачивания'));
      await tester.pumpAndSettle();
      await tester.tap(find.text(downloadFormats[rate]!));
      await tester.pumpAndSettle();
      expect(find.text(downloadFormats[rate]!), findsOneWidget);
    }
    expect(saved, [192, 320, 0]);
  });
  testWidgets('До входа библиотека не показывается', (tester) async {
    await tester.pumpWidget(const MaterialApp(home: Music()));
    expect(find.text('Войти через ВК'), findsOneWidget);
    expect(find.byType(ListTile), findsNothing);
    expect(find.byTooltip('Кеш ВК'), findsOneWidget);
    expect(find.text('Тест MP3 с Mac'), findsOneWidget);
  });

  testWidgets(
    'Баннер входа закрывается крестиком и свайпом без перехода к плееру',
    (tester) async {
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') throw PlatformException(code: 'SESSION');
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      final message = find.textContaining('ВК не подтвердил вход');
      for (final dx in [0.0, -650.0, 650.0]) {
        await tester.tap(find.text('Загрузить мою музыку'));
        await tester.pumpAndSettle();
        expect(message, findsOneWidget);
        if (dx == 0) {
          await tester.tap(find.byTooltip('Закрыть сообщение'));
        } else {
          await tester.drag(message, Offset(dx, 0));
        }
        await tester.pumpAndSettle();
        expect(message, findsNothing);
        expect(find.text('Загрузить мою музыку'), findsOneWidget);
      }
    },
  );

  testWidgets('Сбой обновления не очищает последний удачный список', (
    tester,
  ) async {
    var calls = 0;
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'sync') {
        if (calls++ > 0) throw PlatformException(code: 'INCOMPLETE');
        return '[[1,"Z","B","","7",""],[2,"Z","B","","7",""]]';
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    expect(find.text('B'), findsNWidgets(2));
    await tester.tap(find.byTooltip('Обновить'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Пришла только часть'), findsOneWidget);
    expect(find.text('B'), findsNWidgets(2));
  });
  testWidgets('Журнал доступен до авторизации и экспортируется по нажатию', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final exports = <bool>[];
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'journal') return 'HTTP 200';
      if (call.method == 'export') exports.add(call.arguments as bool);
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.byTooltip('Журнал'));
    await tester.pumpAndSettle();
    expect(find.text('HTTP 200'), findsOneWidget);
    expect(exports, isEmpty);
    await tester.tap(find.text('Сохранить TXT'));
    await tester.tap(find.text('Поделиться'));
    expect(exports, [false, true]);
  });
  testWidgets('Сохранённый трек сохраняет номер и перематывается', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    List<dynamic>? seek;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'cached') return '[[31,"A","B","3:19","7",""]]';
      if (call.method == 'state') return [0, 1, 0, 45000, 199000, 1, 1, -1];
      if (call.method == 'seek') seek = call.arguments as List;
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.byTooltip('Кеш ВК'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('B'));
    await tester.pumpAndSettle();
    expect(find.text('31 · B'), findsOneWidget);
    expect(find.byTooltip('Сохранено'), findsOneWidget);
    expect(find.text('0:45'), findsOneWidget);
    await tester.tap(find.byType(Slider));
    await tester.pumpAndSettle();
    expect(seek![0], 0);
    expect(seek![1], closeTo(99500, 500));
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('Галочки, статистика, буфер и массовое сохранение', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    var started = false;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'sync') {
        return '[[1,"A","One","2:00","1",""],[2,"A","Two","1:00","2",""]]';
      }
      if (call.method == 'cacheInfo') {
        return started
            ? [2, 2, 4500000, 0, 0, 0, 0, 1, 2]
            : [2, 1, 1200000, 0, 0, 0, 0, 2];
      }
      if (call.method == 'state') {
        return [0, 1, 0, 4000, 120000, 1, 0, -1, 45000];
      }
      if (call.method == 'saveAll') started = true;
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    expect(find.byIcon(Icons.check), findsOneWidget);
    await tester.tap(find.text('One'));
    await tester.pumpAndSettle();
    expect(
      tester.widget<Slider>(find.byType(Slider)).secondaryTrackValue,
      45000,
    );
    await tester.tap(find.text('Сохранить все'));
    await tester.pumpAndSettle();
    expect(find.byIcon(Icons.check), findsNWidgets(2));
    expect(
      tester.widget<Slider>(find.byType(Slider)).secondaryTrackValue,
      120000,
    );
    await tester.tap(find.byType(PopupMenuButton<String>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Статистика'));
    await tester.pumpAndSettle();
    expect(find.textContaining('4.5 МБ'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets(
    'Три загрузки следуют за стартом, не за процентами или завершением',
    (tester) async {
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      bool playing = false;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') {
          return jsonEncode(
            List.generate(
              60,
              (i) => [i + 1, 'Artist', 'Song $i', '3:12', '$i', ''],
            ),
          );
        }
        if (call.method == 'state') {
          return [0, playing ? 1 : 0, 0, 0, 192000, 1, 0, -1, 100];
        }
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.text('Загрузить мою музыку'));
      await tester.pumpAndSettle();
      Future<void> event(int n, int progress, {bool allow = true}) async {
        await messenger.handlePlatformMessage(
          mediaChannel.name,
          const StandardMethodCodec().encodeMethodCall(
            MethodCall('cacheRow', [n, progress, allow]),
          ),
          (_) {},
        );
      }

      final scroll = tester.widget<ListView>(find.byType(ListView)).controller!;
      for (final n in [21, 22, 23]) {
        await event(n, -1);
        await event(n, n);
      }
      await tester.pumpAndSettle();
      expect(scroll.offset, greaterThan(0));
      for (final n in [21, 22, 23]) {
        final bar = find.byKey(ValueKey('cache-$n'));
        expect(tester.widget<LinearProgressIndicator>(bar).value, n / 100);
        expect(
          tester.getRect(find.byType(ListView)).contains(tester.getCenter(bar)),
          isTrue,
        );
      }
      scroll.jumpTo(0);
      await event(21, 70);
      await event(22, 80);
      await event(23, -2);
      await tester.pumpAndSettle();
      expect(scroll.offset, 0);
      await event(24, -1);
      await event(24, 5);
      await tester.pumpAndSettle();
      expect(scroll.offset, greaterThan(0));
      scroll.jumpTo(0);
      await tester.pumpAndSettle();
      playing = true;
      await tester.tap(find.text('Song 0'));
      await tester.pumpAndSettle();
      await event(21, -2);
      await event(25, -1, allow: false);
      await event(25, 5);
      await tester.pumpAndSettle();
      expect(scroll.offset, 0);
      await event(22, -2);
      await event(24, -2);
      await event(25, -2);
      playing = false;
      await tester.tap(find.text('Song 0'));
      await tester.pumpAndSettle();
      await event(50, -1);
      await event(50, 42);
      await tester.pumpAndSettle();
      expect(find.text('42%'), findsOneWidget);
      await event(50, -2);
      await tester.pumpAndSettle();
      expect(find.byKey(const ValueKey('cache-50')), findsNothing);
      expect(find.byIcon(Icons.check), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('Карточка без даты и обложки не запускает воспроизведение', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    var plays = 0;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'sync') {
        return '[[1,"Group","Track","2:32","-123_678",""]]';
      }
      if (call.method == 'select') {
        plays++;
      }
      if (call.method == 'state') {
        return [0, 1, 0, 5000, 152000, 1, 0, -1, 15000];
      }
      if (call.method == 'format') {
        return ['audio/mp4a-latm', 192000, 44100, 2];
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    expect(find.byIcon(Icons.music_note_rounded), findsOneWidget);
    await tester.longPress(find.text('Track'));
    await tester.pumpAndSettle();
    expect(plays, 0);
    expect(find.text('-123'), findsOneWidget);
    expect(find.text('678'), findsOneWidget);
    expect(find.text('Дата добавления'), findsOneWidget);
    await tester.tap(find.text('Закрыть'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Track'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('1 · Track'));
    await tester.pumpAndSettle();
    expect(find.text('192 кбит/с'), findsOneWidget);
    expect(find.text('44100 Гц'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('Компактные строки, зазор 1 px, тема и статистика обложек', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    bool? setting;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'sync') {
        return '[[1,"A","First","3:14","1_1",""],[2,"B","Second","4:05","1_2",""]]';
      }
      if (call.method == 'cacheInfo') {
        return [2, 0, 0, 0, 0, 0, 0];
      }
      if (call.method == 'coverStats') {
        return [1, 2, 1, 0, 0];
      }
      if (call.method == 'darkTheme') {
        setting = call.arguments as bool;
        return setting;
      }
      return null;
    });
    addTearDown(() {
      messenger.setMockMethodCallHandler(mediaChannel, null);
      darkTheme.value = true;
      tester.view.resetPhysicalSize();
      tester.view.resetDevicePixelRatio();
    });
    tester.view.devicePixelRatio = 3;
    tester.view.physicalSize = const Size(1080, 2220);
    await tester.pumpWidget(const MusicApp());
    expect(
      Theme.of(tester.element(find.byType(Music))).brightness,
      Brightness.dark,
    );
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    final a = tester.getRect(find.byType(TrackArt).first);
    final b = tester.getRect(find.byType(TrackArt).last);
    expect(a.width, closeTo(a.height, .001));
    expect(a.left, 0);
    expect((b.top - a.bottom) * 3, closeTo(1, .001));
    expect(tester.getTopLeft(find.text('First')).dx, closeTo(88, 1));
    expect(
      tester.getTopRight(find.text('#1')).dx,
      closeTo(tester.getTopRight(find.text('3:14')).dx, .001),
    );
    expect(
      tester.getTopLeft(find.text('#1')).dy,
      lessThan(tester.getTopLeft(find.text('3:14')).dy),
    );
    await tester.tap(find.byType(PopupMenuButton<String>));
    await tester.pumpAndSettle();
    final settingsIcon = find.byIcon(Icons.settings_outlined);
    final darkIconColor = tester.widget<Icon>(settingsIcon).color;
    expect(find.byIcon(Icons.logout), findsOneWidget);
    expect(find.text('Большой плеер'), findsNothing);
    expect(find.text('Тест MP3 с Mac'), findsNothing);
    await tester.tap(find.text('Настройки'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Тёмная тема'));
    await tester.pumpAndSettle();
    expect(setting, false);
    expect(
      Theme.of(tester.element(find.byType(SettingsScreen))).brightness,
      Brightness.light,
    );
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(find.text('First'), findsOneWidget);
    await tester.tap(find.byType(PopupMenuButton<String>));
    await tester.pumpAndSettle();
    expect(tester.widget<Icon>(settingsIcon).color, isNot(darkIconColor));
    await tester.tap(find.text('Статистика'));
    await tester.pumpAndSettle();
    expect(find.text('Обложки доступны · 1 из 2'), findsOneWidget);
    expect(find.textContaining('Не проверено · 1'), findsOneWidget);
  });
  testWidgets(
    'Первый запуск №75 сохраняет прокрутку, кеш важнее ошибки потока',
    (tester) async {
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') {
          return jsonEncode(
            List.generate(
              120,
              (i) => [i + 1, 'Artist', 'Title ${i + 1}', '3:12', '$i', ''],
            ),
          );
        }
        if (call.method == 'cacheInfo') {
          return [120, 1, 0, 0, 0, 0, 0, 74];
        }
        if (call.method == 'unavailable') {
          return [74, 76];
        }
        if (call.method == 'select') {
          await Future<void>.delayed(const Duration(milliseconds: 500));
        }
        if (call.method == 'state') {
          return [74, 1, 0, 100, 192000, 1, 0, -1, 5000];
        }
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.text('Загрузить мою музыку'));
      await tester.pumpAndSettle();
      final view = tester.widget<ListView>(find.byType(ListView));
      final offset = view.itemExtent! * 73;
      view.controller!.jumpTo(offset);
      await tester.pumpAndSettle();
      expect(find.byIcon(Icons.check), findsOneWidget);
      expect(find.byTooltip('Нет доступного потока'), findsOneWidget);
      await tester.tap(find.text('Title 75'));
      await tester.pump(const Duration(milliseconds: 100));
      expect(view.controller!.offset, offset);
      await tester.pumpAndSettle();
      expect(view.controller!.offset, offset);
      expect(find.text('75 · Title 75'), findsOneWidget);
      view.controller!.jumpTo(0);
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Показать в списке'));
      await tester.pumpAndSettle();
      expect(find.text('Title 75'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('Фильтр не меняет плеер, режим и переходы передаются очереди', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final calls = <MethodCall>[];
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      calls.add(call);
      if (call.method == 'sync') {
        return '[[1,"A","One","2:00","1",""],[2,"B","Two","2:00","2",""]]';
      }
      if (call.method == 'cached') {
        return call.arguments == true ? '[[2,"B","Two","2:00","2",""]]' : '[]';
      }
      if (call.method == 'state') return [0, 1, 0, 45000, 120000, 1, 0, -1];
      return null;
    });
    addTearDown(() {
      playbackMode = 0;
      messenger.setMockMethodCallHandler(mediaChannel, null);
    });
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('One'));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Кеш ВК'));
    await tester.pumpAndSettle();
    expect(find.text('One'), findsNothing);
    expect(find.text('1 · One'), findsOneWidget);
    expect(find.byTooltip('Пауза'), findsOneWidget);
    expect(find.byTooltip('Сохранить'), findsOneWidget);
    await tester.tap(find.byTooltip('Показать в списке'));
    await tester.pumpAndSettle();
    expect(find.text('One'), findsOneWidget);
    for (final label in ['По кругу', 'В случайном порядке', 'Повторять трек']) {
      await tester.tap(find.byTooltip(label));
      await tester.pumpAndSettle();
    }
    await tester.tap(find.byTooltip('Следующий'));
    await tester.pumpAndSettle();
    expect(calls.where((c) => c.method == 'mode').map((c) => c.arguments), [
      1,
      2,
      0,
    ]);
    expect(calls.singleWhere((c) => c.method == 'step').arguments, 1);
    expect(calls.where((c) => c.method == 'select').length, 1);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('Возобновление с позиции в кеше при запуске', (tester) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'resume') return true;
      if (call.method == 'resumeRows') return '[[5,"A","Five","3:00","5",""]]';
      if (call.method == 'state') return [0, 1, 0, 83000, 180000, 1, 1, -1];
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.pumpAndSettle();
    expect(find.text('5 · Five'), findsOneWidget);
    expect(find.text('1:23'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('Старт из кеша до окончания синхронизации, без перезапуска', (
    tester,
  ) async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final wait = Completer<String>();
    const rows = '[[1,"A","First","2:00","1",""]]';
    var resumes = 0;
    var syncing = false;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'restore') return rows;
      if (call.method == 'resume') {
        resumes++;
        return true;
      }
      if (call.method == 'sync') {
        syncing = call.arguments == true;
        return wait.future;
      }
      if (call.method == 'state') {
        return [0, 1, 0, 42000, 120000, 1, 1, -1, 0, 0];
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(syncing, isTrue);
    expect(find.text('0:42'), findsOneWidget);
    expect(find.byTooltip('Пауза'), findsOneWidget);
    wait.complete(rows);
    await tester.pumpAndSettle();
    expect(find.text('0:42'), findsOneWidget);
    expect(resumes, 1);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets(
    'Переходы к краям списка и автоматические скачки без центрирования',
    (tester) async {
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      final rows = jsonEncode(
        List.generate(60, (i) => [i + 1, 'A', 'Song $i', '2:00', '$i', '']),
      );
      int index = 0, advances = 0;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') return rows;
        if (call.method == 'step') {
          index += call.arguments as int;
          advances++;
        }
        if (call.method == 'state') {
          return [index, 1, 0, 1000, 120000, 1, 0, -1, 0, advances];
        }
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.text('Загрузить мою музыку'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Song 0'));
      await tester.pumpAndSettle();
      final view = tester.widget<ListView>(find.byType(ListView));
      final pos = view.controller!.position;
      final height = view.itemExtent!;
      await tester.tap(find.byTooltip('Следующий'));
      await tester.pumpAndSettle();
      expect(pos.pixels, 0);
      index = 19;
      await tester.tap(find.byTooltip('Следующий'));
      await tester.pumpAndSettle();
      expect(pos.pixels + pos.viewportDimension, closeTo(21 * height, 0.01));
      pos.jumpTo(20 * height);
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Предыдущий'));
      await tester.pumpAndSettle();
      expect(pos.pixels, closeTo(19 * height, 0.01));
      index = 43;
      advances++;
      await tester.pump(const Duration(milliseconds: 510));
      await tester.pumpAndSettle();
      expect(pos.pixels + pos.viewportDimension, closeTo(44 * height, 0.01));
      index = 0;
      advances++;
      await tester.pump(const Duration(milliseconds: 510));
      await tester.pumpAndSettle();
      expect(pos.pixels, 0);
      pos.jumpTo(9 * height);
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(pos.pixels, closeTo(9 * height, 0.01));
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'Поиск, большой плеер и подтверждение смены только для локальной обложки',
    (tester) async {
      final messenger =
          TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      var style = 3;
      var playing = true;
      var index = 0;
      var changes = 0;
      final pixel = base64Decode(
        'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLttAAAAABJRU5ErkJggg==',
      );
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        switch (call.method) {
          case 'cached':
            return '[[1,"Океан","Прибой","3:19","7",""],[2,"Лес","Листья","3:19","8",""]]';
          case 'state':
            return [
              index,
              playing ? 1 : 0,
              0,
              45000,
              199000,
              1,
              1,
              -1,
              0,
              0,
              1 - index,
              1 - index,
            ];
          case 'toggle':
            playing = !playing;
            return null;
          case 'step':
            index = 1 - index;
            return null;
          case 'cover':
            return [pixel, style, 'id:7'];
          case 'regenerate':
            expect(call.arguments, ['id:7', 3]);
            changes++;
            style = 1;
            return true;
        }
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.byTooltip('Кеш ВК'));
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Поиск'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), 'ОКЕ');
      await tester.pumpAndSettle();
      expect(find.text('Листья'), findsNothing);
      await tester.tap(find.text('Прибой'));
      await tester.pumpAndSettle();
      await tester.fling(find.byType(PageView), const Offset(-650, 0), 1500);
      await tester.pumpAndSettle();
      expect(find.byTooltip('Скачать в Загрузки'), findsOneWidget);
      addTearDown(() => tester.binding.setSurfaceSize(null));
      for (final width in [320.0, 412.0]) {
        await tester.binding.setSurfaceSize(Size(width, 900));
        await tester.pumpAndSettle();
        final play = tester.getRect(find.byTooltip('Пауза'));
        final next = tester.getRect(find.byTooltip('Следующий'));
        final download = tester.getRect(find.byTooltip('Скачать в Загрузки'));
        expect(play.width, greaterThan(next.width));
        expect(next.width, greaterThan(download.width));
        expect(download.width, greaterThanOrEqualTo(48));
        expect(play.bottom, closeTo(876, 1));
      }
      expect(
        tester.getCenter(find.byTooltip('Об этой обложке')).dy,
        closeTo(tester.getCenter(find.text('Сейчас играет')).dy, 1),
      );
      expect(
        tester.getBottomLeft(find.byTooltip('Скачать в Загрузки')).dy,
        lessThanOrEqualTo(tester.getTopLeft(find.byType(Slider)).dy),
      );
      await tester.tap(find.byTooltip('Пауза'));
      await tester.pumpAndSettle();
      expect(find.byType(TrackArt), findsNWidgets(3));
      await tester.tap(find.byTooltip('Следующий'));
      await tester.pumpAndSettle();
      expect(find.text('Листья'), findsOneWidget);
      await tester.tap(find.byTooltip('Играть'));
      await tester.pumpAndSettle();
      expect(find.byType(TrackArt), findsOneWidget);
      await tester.tap(find.byTooltip('Об этой обложке'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Понятно'));
      await tester.pumpAndSettle();
      for (final action in ['Отмена', 'Сгенерировать']) {
        await tester.longPress(find.byType(TrackArt).last);
        await tester.pumpAndSettle();
        expect(find.textContaining('Хребты'), findsOneWidget);
        await tester.tap(find.text(action));
        await tester.pumpAndSettle();
        expect(changes, action == 'Отмена' ? 0 : 1);
      }
      await tester.longPress(find.byType(TrackArt).last);
      await tester.pumpAndSettle();
      expect(find.textContaining('Спектр'), findsOneWidget);
      await tester.tap(find.text('Отмена'));
      await tester.pumpAndSettle();
      style = -1;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(body: TrackArt(index: 0, size: 220, onChanged: () {})),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.byTooltip('Об этой обложке'), findsNothing);
    },
  );
  for (final full in [false, true]) {
    testWidgets('Drag across track change does not seek, fullPlayer=$full', (
      tester,
    ) async {
      var index = 0;
      final seeks = <dynamic>[];
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') {
          return '[[1,"A","One","3:00","1",""],[2,"B","Two","3:00","2",""]]';
        }
        if (call.method == 'state') {
          return [index, 1, 0, 1000, 180000, 1, 0, -1, 0, index];
        }
        if (call.method == 'seek') seeks.add(call.arguments);
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.text('Загрузить мою музыку'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('One'));
      await tester.pumpAndSettle();
      if (full) {
        await tester.fling(find.byType(PageView), const Offset(-650, 0), 1500);
        await tester.pumpAndSettle();
      }
      final drag = await tester.startGesture(
        tester.getCenter(find.byType(Slider)),
      );
      await tester.pump(const Duration(milliseconds: 50));
      await drag.moveBy(const Offset(60, 0));
      await tester.pump();
      index = 1; // The player advances on its own.
      await tester.pump(const Duration(milliseconds: 600));
      await drag.moveBy(const Offset(30, 0));
      await tester.pump();
      await drag.up();
      await tester.pumpAndSettle();
      expect(seeks, isEmpty);
      await tester.pumpWidget(const SizedBox());
    });
  }
  for (final width in [320.0, 412.0]) {
    testWidgets('Длинные поля не сдвигают панель на ширине $width', (
      tester,
    ) async {
      final long = 'Very long text ' * 12;
      final rows = [
        ['Artist', 'Title'],
        ['Artist', long],
        [long, 'Title'],
        [long, long],
      ];
      var index = 0;
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(mediaChannel, (call) async {
        if (call.method == 'sync') {
          return jsonEncode([
            for (var i = 0; i < rows.length; i++)
              [i + 1, ...rows[i], '3:00', '$i', ''],
          ]);
        }
        if (call.method == 'state') {
          return [index, 1, 0, 45000, 180000, 1, 0, -1, 0, index];
        }
        if (call.method == 'step') index++;
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.binding.setSurfaceSize(Size(width, 840));
      await tester.pumpWidget(const MaterialApp(home: Music()));
      await tester.tap(find.text('Загрузить мою музыку'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Title').first);
      await tester.pumpAndSettle();
      await tester.fling(find.byType(PageView), const Offset(-300, 0), 1500);
      await tester.pumpAndSettle();
      List<Rect> controls() => [
        tester.getRect(find.byTooltip('Скачать в Загрузки')),
        tester.getRect(find.byType(Slider)),
        tester.getRect(find.byTooltip('Пауза')),
        tester.getRect(find.byTooltip('Следующий')),
      ];
      final initial = controls();
      for (final icon in [Icons.skip_previous, Icons.pause, Icons.skip_next]) {
        final button = tester.widget<IconButton>(
          find.widgetWithIcon(IconButton, icon),
        );
        expect(
          button.style!.shape!.resolve({}),
          const RoundedRectangleBorder(),
        );
        expect(
          button.style!.side?.resolve({})?.width,
          icon == Icons.pause ? 4.0 : null,
        );
      }
      for (var i = 1; i < rows.length; i++) {
        await tester.tap(find.byTooltip('Следующий'));
        await tester.pumpAndSettle();
        expect(find.text(long), findsNWidgets(i == 3 ? 2 : 1));
        expect(controls(), initial, reason: 'row $i');
      }
    });
  }
  testWidgets('Свайп и автопереход двигают обложки в порядке очереди', (
    tester,
  ) async {
    var index = 0, direction = 1;
    var playing = true;
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      switch (call.method) {
        case 'sync':
          return '[[1,"Artist","First","3:00","1",""],[2,"B","Second","3:00","2",""],[3,"C","Third","3:00","3",""]]';
        case 'state':
          return [
            index,
            playing ? 1 : 0,
            0,
            45000,
            180000,
            1,
            0,
            -1,
            0,
            index,
            (index + 2) % 3,
            (index + 1) % 3,
            direction,
          ];
        case 'swipe':
          direction = call.arguments as int;
          index = (index + direction) % 3;
        case 'toggle':
          playing = !playing;
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.binding.setSurfaceSize(const Size(400, 850));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('First'));
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-320, 0), 1500);
    await tester.pumpAndSettle();
    Finder art(int i) =>
        find.byWidgetPredicate((w) => w is TrackArt && w.index == i);
    Future<void> transition(int from, int to, int sign) async {
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 140));
      expect((tester.getCenter(art(from)).dx - 200) * sign, lessThan(-10));
      expect((tester.getCenter(art(to)).dx - 200) * sign, greaterThan(10));
      await tester.pumpAndSettle();
      expect(tester.getCenter(art(to)).dx, closeTo(200, 1));
      expect(find.byType(TrackArt), findsNWidgets(playing ? 1 : 3));
    }

    await tester.drag(art(0), const Offset(-130, 0));
    await transition(0, 1, 1);
    await tester.drag(art(1), const Offset(130, 0));
    await transition(1, 0, -1);
    direction = 1;
    index = 1;
    await tester.pump(const Duration(milliseconds: 510));
    await transition(0, 1, 1);
    await tester.tap(find.byTooltip('Пауза'));
    await tester.pumpAndSettle();
    await tester.drag(art(1), const Offset(-130, 0));
    await transition(1, 2, 1);
    expect(find.byTooltip('Играть'), findsOneWidget);
    await tester.fling(find.text('Third'), const Offset(320, 0), 1500);
    await tester.pumpAndSettle();
    expect(find.text('Сейчас играет'), findsNothing);
  });
  testWidgets('Отклик трёх кнопок независим и учитывает настройку анимаций', (
    tester,
  ) async {
    final calls = <String>[];
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(mediaChannel, (call) async {
      if (call.method == 'sync') return '[[1,"Artist","Title","3:00","1",""]]';
      if (call.method == 'state') return [0, 1, 0, 0, 180000, 1, 0, -1, 0, 0];
      if (call.method == 'step' || call.method == 'toggle') {
        calls.add(call.method);
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(mediaChannel, null));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.binding.setSurfaceSize(const Size(400, 850));
    await tester.pumpWidget(const MaterialApp(home: Music()));
    await tester.tap(find.text('Загрузить мою музыку'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Title'));
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-320, 0), 1500);
    await tester.pumpAndSettle();

    final buttons = [
      'Предыдущий',
      'Пауза',
      'Следующий',
    ].map(find.byTooltip).toList();
    double width(Finder f) =>
        tester.getTopRight(f).dx - tester.getTopLeft(f).dx;
    final widths = buttons.map(width).toList();
    for (final button in buttons) {
      final i = buttons.indexOf(button);
      await tester.tap(button);
      await tester.pump();
      expect(calls.length, i + 1);
      await tester.pump(const Duration(milliseconds: 70));
      expect(width(button), lessThan(widths[i]));
      for (final other in buttons.where((b) => b != button)) {
        expect(width(other), widths[buttons.indexOf(other)]);
      }
      await tester.pump(const Duration(milliseconds: 110));
      expect(width(button), greaterThan(widths[i]));
      await tester.pumpAndSettle();
      expect(buttons.map(width), widths);
    }
    await tester.tap(buttons.last);
    await tester.pump(const Duration(milliseconds: 40));
    await tester.tap(buttons.last);
    await tester.pumpAndSettle();
    expect(calls.length, 5);
    expect(buttons.map(width), widths);

    final dispatcher = tester.binding.platformDispatcher;
    addTearDown(dispatcher.clearAccessibilityFeaturesTestValue);
    dispatcher.accessibilityFeaturesTestValue = const FakeAccessibilityFeatures(
      disableAnimations: true,
    );
    await tester.pumpAndSettle();
    await tester.tap(buttons.first);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 70));
    expect(calls.length, 6);
    expect(buttons.map(width), widths);
  });
}
