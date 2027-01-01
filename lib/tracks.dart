import 'dart:convert';

bool allowed(Uri uri) =>
    uri.scheme == 'https' &&
    [
      'vk.com',
      'vk.ru',
      'vk.id',
      'vk.me',
    ].any((d) => uri.host == d || uri.host.endsWith('.$d'));

typedef Track = ({
  int index,
  String artist,
  String title,
  String duration,
  String id,
  String added,
});

List<Track> decodeTracks(String result) {
  final rows = jsonDecode(result) as List;
  return [
    for (final r in rows)
      (
        index: r[0] as int,
        artist: r[1] as String,
        title: r[2] as String,
        duration: r[3] as String,
        id: r[4] as String,
        added: r[5] as String,
      ),
  ];
}

// A growing snapshot must preserve every previous position, including repeats.
bool extendsSnapshot(List<Track> before, List<Track> after) {
  if (after.length < before.length) return false;
  for (var i = 0; i < after.length; i++) {
    if (after[i].index != i + 1 ||
        (i < before.length && before[i] != after[i])) {
      return false;
    }
  }
  return true;
}
