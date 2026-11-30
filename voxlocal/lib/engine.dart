import 'dart:convert';
import 'dart:ffi' as ffi;
import 'dart:io' show Platform;
import 'package:ffi/ffi.dart';

typedef _NewNative = ffi.Pointer<ffi.Void> Function(ffi.Uint16);
typedef _NewDart = ffi.Pointer<ffi.Void> Function(int);
typedef _FreeNative = ffi.Void Function(ffi.Pointer<ffi.Void>);
typedef _FreeDart = void Function(ffi.Pointer<ffi.Void>);
typedef _PeerNative = ffi.Int32 Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Char>);
typedef _PeerDart = int Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Char>);
typedef _MuteNative = ffi.Void Function(ffi.Pointer<ffi.Void>, ffi.Int32);
typedef _MuteDart = void Function(ffi.Pointer<ffi.Void>, int);
typedef _SendNative = ffi.Int32 Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Int16>, ffi.IntPtr);
typedef _SendDart = int Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Int16>, int);
typedef _ReceiveNative = ffi.IntPtr Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Int16>, ffi.IntPtr);
typedef _ReceiveDart = int Function(ffi.Pointer<ffi.Void>, ffi.Pointer<ffi.Int16>, int);
typedef _StatsNative = ffi.Pointer<ffi.Char> Function(ffi.Pointer<ffi.Void>);
typedef _StringFreeNative = ffi.Void Function(ffi.Pointer<ffi.Char>);
typedef _StringFreeDart = void Function(ffi.Pointer<ffi.Char>);

/// Thin, ownership-safe Dart binding to the Rust UDP voice transport.
class VoxEngine {
  VoxEngine._(this._lib, this._handle);
  final ffi.DynamicLibrary _lib;
  ffi.Pointer<ffi.Void> _handle;
  late final _NewDart _new = _lib.lookupFunction<_NewNative, _NewDart>('vox_engine_new');
  late final _FreeDart _free = _lib.lookupFunction<_FreeNative, _FreeDart>('vox_engine_free');
  late final _PeerDart _add = _lib.lookupFunction<_PeerNative, _PeerDart>('vox_engine_add_peer');
  late final _PeerDart _remove = _lib.lookupFunction<_PeerNative, _PeerDart>('vox_engine_remove_peer');
  late final _MuteDart _setMuted = _lib.lookupFunction<_MuteNative, _MuteDart>('vox_engine_set_muted');
  late final _SendDart _send = _lib.lookupFunction<_SendNative, _SendDart>('vox_engine_send_pcm');
  late final _ReceiveDart _receive = _lib.lookupFunction<_ReceiveNative, _ReceiveDart>('vox_engine_receive_pcm');
  late final _StatsNative _stats = _lib.lookupFunction<_StatsNative, _StatsNative>('vox_engine_stats');
  late final _StringFreeDart _stringFree = _lib.lookupFunction<_StringFreeNative, _StringFreeDart>('vox_string_free');

  static ffi.DynamicLibrary _open() {
    if (Platform.isAndroid) return ffi.DynamicLibrary.open('libvoxlocal_engine.so');
    if (Platform.isWindows) return ffi.DynamicLibrary.open('voxlocal_engine.dll');
    if (Platform.isIOS) return ffi.DynamicLibrary.process();
    throw UnsupportedError('VoxLocal audio is supported on Android, iOS, and Windows.');
  }

  static VoxEngine bind(int port) {
    final lib = _open();
    final provisional = VoxEngine._(lib, ffi.nullptr);
    final handle = provisional._new(port);
    if (handle == ffi.nullptr) throw StateError('Could not bind UDP port $port. Try another local port.');
    return VoxEngine._(lib, handle);
  }

  bool addPeer(String address) {
    final value = address.toNativeUtf8().cast<ffi.Char>();
    try { return _add(_handle, value) == 1; } finally { calloc.free(value); }
  }
  bool removePeer(String address) {
    final value = address.toNativeUtf8().cast<ffi.Char>();
    try { return _remove(_handle, value) == 1; } finally { calloc.free(value); }
  }
  void setMuted(bool muted) { if (_handle != ffi.nullptr) _setMuted(_handle, muted ? 1 : 0); }
  void sendPcm(List<int> samples) {
    if (samples.isEmpty || _handle == ffi.nullptr) return;
    final ptr = calloc<ffi.Int16>(samples.length);
    try {
      for (var i = 0; i < samples.length; i++) { ptr[i] = samples[i]; }
      _send(_handle, ptr, samples.length);
    } finally { calloc.free(ptr); }
  }
  List<int> receivePcm([int capacity = 2400]) {
    if (_handle == ffi.nullptr) return const [];
    final ptr = calloc<ffi.Int16>(capacity);
    try {
      final count = _receive(_handle, ptr, capacity);
      return List<int>.generate(count, (i) => ptr[i], growable: false);
    } finally { calloc.free(ptr); }
  }
  Map<String, dynamic> get stats {
    final ptr = _stats(_handle);
    if (ptr == ffi.nullptr) return const {'local_port': 0, 'peers': []};
    try { return jsonDecode(ptr.cast<Utf8>().toDartString()) as Map<String, dynamic>; }
    finally { _stringFree(ptr); }
  }
  void dispose() {
    if (_handle != ffi.nullptr) { _free(_handle); _handle = ffi.nullptr; }
  }
}
