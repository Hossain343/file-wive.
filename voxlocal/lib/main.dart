import 'dart:async';
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter_pcm_sound/flutter_pcm_sound.dart';
import 'package:record/record.dart';
import 'engine.dart';

void main() => runApp(const VoxLocalApp());

const _bg = Color(0xFF0A0D12);
const _panel = Color(0xFF121821);
const _line = Color(0xFF222D39);
const _mint = Color(0xFF71E4C1);

class VoxLocalApp extends StatelessWidget {
  const VoxLocalApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'VoxLocal', debugShowCheckedModeBanner: false,
    theme: ThemeData(useMaterial3: true, brightness: Brightness.dark, scaffoldBackgroundColor: _bg,
      colorScheme: ColorScheme.fromSeed(seedColor: _mint, brightness: Brightness.dark, surface: _panel),
      fontFamily: 'Roboto', inputDecorationTheme: InputDecorationTheme(filled: true, fillColor: const Color(0xFF0C1118),
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(13), borderSide: const BorderSide(color: _line)),
        enabledBorder: OutlineInputBorder(borderRadius: BorderRadius.circular(13), borderSide: const BorderSide(color: _line)),
        contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 15))),
    home: const VoiceHome(),
  );
}

class VoiceHome extends StatefulWidget { const VoiceHome({super.key}); @override State<VoiceHome> createState() => _VoiceHomeState(); }
class _VoiceHomeState extends State<VoiceHome> with WidgetsBindingObserver {
  final _recorder = AudioRecorder();
  final _address = TextEditingController();
  final _portInput = TextEditingController(text: '45890');
  VoxEngine? _engine;
  List<InputDevice> _inputDevices = [];
  InputDevice? _selectedInput;
  StreamSubscription<Uint8List>? _micStream;
  Timer? _telemetryTimer;
  Timer? _playbackTimer;
  List<Map<String, dynamic>> _peers = [];
  List<String> _localIps = [];
  String? _error;
  String _engineState = 'Starting local engine';
  bool _micOn = false;
  bool _muted = false;
  bool _pushToTalk = false;
  bool _pttHeld = false;
  bool _playbackReady = false;
  double _level = 0;
  int _port = 45890;

  @override void initState() { super.initState(); WidgetsBinding.instance.addObserver(this); _init(); }
  @override void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state != AppLifecycleState.resumed && _micOn) { _stopMic(); }
  }
  Future<void> _init() async {
    await _refreshIps();
    _startEngine(_port);
  }
  Future<void> _refreshIps() async {
    try {
      final interfaces = await NetworkInterface.list(type: InternetAddressType.IPv4, includeLoopback: false);
      if (mounted) setState(() => _localIps = interfaces.expand((i) => i.addresses).map((a) => a.address).toSet().toList());
    } catch (_) { }
  }
  void _startEngine(int port) {
    try {
      final engine = VoxEngine.bind(port);
      _engine?.dispose(); _engine = engine;
      engine.setMuted(!_micOn || _muted);
      _port = port; _engineState = 'Direct LAN transport ready'; _error = null;
      if (!_playbackReady) _setupPlayback();
      _telemetryTimer?.cancel();
      _telemetryTimer = Timer.periodic(const Duration(milliseconds: 500), (_) => _refreshStats());
    } catch (e) { _engineState = 'Engine unavailable'; _error = '$e'; }
    if (mounted) setState(() {});
  }
  Future<void> _setupPlayback() async {
    try {
      await FlutterPcmSound.setup(sampleRate: 24000, channelCount: 1);
      await FlutterPcmSound.setFeedThreshold(480);
      await FlutterPcmSound.start();
      _playbackReady = true;
      _playbackTimer?.cancel();
      _playbackTimer = Timer.periodic(const Duration(milliseconds: 10), (_) => _playIncoming());
    } catch (e) {
      if (mounted) setState(() => _error = 'Audio output is unavailable on this device: $e');
    }
  }
  Future<void> _playIncoming() async {
    if (!_playbackReady) return;
    final samples = _engine?.receivePcm(2400) ?? const <int>[];
    if (samples.isNotEmpty) {
      try { await FlutterPcmSound.feed(PcmArrayInt16.fromList(samples)); } catch (_) { }
    }
  }
  void _refreshStats() {
    try {
      final stats = _engine?.stats;
      if (stats == null || !mounted) return;
      setState(() { _peers = (stats['peers'] as List? ?? []).cast<Map<String, dynamic>>(); });
    } catch (_) { }
  }
  Future<void> _addPeer() async {
    final address = _address.text.trim();
    if (address.isEmpty) return;
    if (_engine?.addPeer(address) == true) {
      _address.clear(); _refreshStats();
      _toast('Peer added. Both devices must add the other device.');
    } else { _toast('Could not add peer. Enter an IPv4 address and UDP port, for example 192.168.1.24:45890.'); }
  }
  Future<void> _removePeer(String address) async { _engine?.removePeer(address); _refreshStats(); }
  Future<void> _toggleMic() async {
    if (_micOn) { await _stopMic(); return; }
    try {
      if (!await _recorder.hasPermission()) { _toast('Microphone permission is required for voice chat.'); return; }
      await _loadInputDevices();
      final stream = await _recorder.startStream(RecordConfig(encoder: AudioEncoder.pcm16bits, sampleRate: 24000, numChannels: 1, device: _selectedInput));
      _micStream = stream.listen(_onMicData, onError: (Object e) { if (mounted) setState(() => _error = 'Microphone: $e'); });
      setState(() { _micOn = true; _muted = false; _error = null; });
      _engine?.setMuted(false);
    } catch (e) { setState(() => _error = 'Could not start microphone/audio: $e'); }
  }
  Future<void> _loadInputDevices() async {
    try { final devices = await _recorder.listInputDevices(); if (mounted) setState(() => _inputDevices = devices); }
    catch (_) { }
  }
  void _onMicData(Uint8List bytes) {
    if (bytes.length < 2) return;
    var sum = 0.0;
    final samples = <int>[];
    for (var i = 0; i + 1 < bytes.length; i += 2) {
      final v = (bytes[i] | (bytes[i + 1] << 8)).toSigned(16);
      samples.add(v); sum += (v / 32768) * (v / 32768);
    }
    if (samples.isNotEmpty && !_muted && (!_pushToTalk || _pttHeld)) _engine?.sendPcm(samples);
    final rms = samples.isEmpty ? 0.0 : math.sqrt(sum / samples.length);
    if (mounted) setState(() => _level = (_muted ? 0 : rms * 3).clamp(0.0, 1.0));
  }
  Future<void> _stopMic() async {
    await _micStream?.cancel(); _micStream = null;
    try { await _recorder.stop(); } catch (_) { }
    _engine?.setMuted(true);
    if (mounted) setState(() { _micOn = false; _level = 0; });
  }
  void _toggleMute() { setState(() => _muted = !_muted); _engine?.setMuted(_muted); }
  Future<void> _changePort() async {
    final port = int.tryParse(_portInput.text);
    if (port == null || port < 1 || port > 65535) { _toast('Choose a UDP port from 1 to 65535.'); return; }
    if (_peers.isNotEmpty) { _toast('Remove peers before changing the listening port.'); return; }
    _startEngine(port);
  }
  void _toast(String message) { if (!mounted) return; ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message), behavior: SnackBarBehavior.floating)); }
  @override void dispose() {
    _telemetryTimer?.cancel(); _playbackTimer?.cancel(); _micStream?.cancel(); _recorder.dispose(); _engine?.dispose();
    WidgetsBinding.instance.removeObserver(this); _address.dispose(); _portInput.dispose(); super.dispose();
  }

  @override Widget build(BuildContext context) {
    final wide = MediaQuery.sizeOf(context).width >= 850;
    return Scaffold(body: SafeArea(child: Center(child: ConstrainedBox(constraints: const BoxConstraints(maxWidth: 1240),
      child: Padding(padding: EdgeInsets.symmetric(horizontal: wide ? 38 : 20, vertical: 20),
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          _header(wide), const SizedBox(height: 28),
          Expanded(child: wide ? Row(crossAxisAlignment: CrossAxisAlignment.start, children: [Expanded(flex: 6, child: _mainColumn()), const SizedBox(width: 22), Expanded(flex: 4, child: _sideColumn())]) : _mainColumn()),
          const SizedBox(height: 16), _footer(),
        ])))));
  }
  Widget _header(bool wide) => Row(children: [
    Container(width: 44, height: 44, decoration: BoxDecoration(color: _mint.withOpacity(.12), borderRadius: BorderRadius.circular(15)), child: const Icon(Icons.graphic_eq_rounded, color: _mint, size: 25)),
    const SizedBox(width: 13), Column(crossAxisAlignment: CrossAxisAlignment.start, children: [const Text('VoxLocal', style: TextStyle(fontSize: 21, fontWeight: FontWeight.w700, letterSpacing: -.4)), Text('DIRECT VOICE · PRIVATE BY DESIGN', style: TextStyle(fontSize: 9, letterSpacing: 1.25, color: Colors.white.withOpacity(.48), fontWeight: FontWeight.w700))]),
    const Spacer(), _statusPill(_engine == null ? 'OFFLINE' : 'LAN READY', _engine == null ? Colors.orangeAccent : _mint),
  ]);
  Widget _mainColumn() => SingleChildScrollView(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    _heroCard(), const SizedBox(height: 18),
    if (_error != null) _errorCard(_error!),
    if (_error != null) const SizedBox(height: 16),
    if (MediaQuery.sizeOf(context).width < 850) ...[_peerSection(), const SizedBox(height: 18), _networkSection()],
  ]));
  Widget _sideColumn() => Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [Expanded(child: SingleChildScrollView(child: _peerSection())), const SizedBox(height: 18), _networkSection()]);
  Widget _heroCard() => Container(padding: const EdgeInsets.all(24), decoration: BoxDecoration(gradient: const LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [Color(0xFF18232D), Color(0xFF10171F)]), borderRadius: BorderRadius.circular(24), border: Border.all(color: _line)), child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    Row(children: [const Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [Text('Your voice,', style: TextStyle(color: Colors.white54, fontSize: 17)), Text('without the middleman.', style: TextStyle(fontSize: 24, fontWeight: FontWeight.w700, letterSpacing: -.7))])), _micBadge()]),
    const SizedBox(height: 22), _meter(), const SizedBox(height: 20),
    Wrap(spacing: 10, runSpacing: 10, children: [
      FilledButton.icon(onPressed: _engine == null ? null : _toggleMic, icon: Icon(_micOn ? Icons.stop_rounded : Icons.mic_rounded), label: Text(_micOn ? 'Stop microphone' : 'Enable microphone'), style: FilledButton.styleFrom(backgroundColor: _mint, foregroundColor: const Color(0xFF062218), padding: const EdgeInsets.symmetric(horizontal: 17, vertical: 14))),
      OutlinedButton.icon(onPressed: _micOn ? _toggleMute : null, icon: Icon(_muted ? Icons.mic_off_rounded : Icons.volume_up_rounded), label: Text(_muted ? 'Unmute' : 'Mute'), style: OutlinedButton.styleFrom(foregroundColor: Colors.white, side: const BorderSide(color: _line), padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 14))),
      OutlinedButton.icon(onPressed: () => setState(() => _pushToTalk = !_pushToTalk), icon: Icon(_pushToTalk ? Icons.keyboard_alt_rounded : Icons.multitrack_audio_rounded), label: Text(_pushToTalk ? 'PTT mode' : 'Open mic'), style: OutlinedButton.styleFrom(foregroundColor: _pushToTalk ? _mint : Colors.white70, side: const BorderSide(color: _line), padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 14))),
    ]),
    if (_pushToTalk) ...[const SizedBox(height: 16), GestureDetector(onTapDown: (_) => setState(() => _pttHeld = true), onTapUp: (_) => setState(() => _pttHeld = false), onTapCancel: () => setState(() => _pttHeld = false), child: Container(height: 48, alignment: Alignment.center, decoration: BoxDecoration(color: _pttHeld ? _mint.withOpacity(.18) : const Color(0xFF0B1219), borderRadius: BorderRadius.circular(13), border: Border.all(color: _pttHeld ? _mint : _line)), child: Text(_pttHeld ? 'TRANSMITTING · RELEASE TO MUTE' : 'HOLD TO TALK', style: TextStyle(color: _pttHeld ? _mint : Colors.white70, fontSize: 11, letterSpacing: 1.2, fontWeight: FontWeight.w700))))],
    const SizedBox(height: 17), Row(children: [Icon(Icons.lock_outline_rounded, size: 14, color: Colors.white.withOpacity(.42)), const SizedBox(width: 7), Expanded(child: Text('Audio travels directly over your local Wi-Fi. No accounts or cloud relay.', style: TextStyle(fontSize: 11, height: 1.35, color: Colors.white.withOpacity(.49))))]),
  ]));
  Widget _micBadge() => Container(padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 8), decoration: BoxDecoration(color: _micOn ? _mint.withOpacity(.1) : Colors.white.withOpacity(.04), borderRadius: BorderRadius.circular(20)), child: Row(children: [Container(width: 7, height: 7, decoration: BoxDecoration(shape: BoxShape.circle, color: _micOn && !_muted ? _mint : Colors.white30)), const SizedBox(width: 7), Text(!_micOn ? 'MIC OFF' : _muted ? 'MUTED' : 'LIVE', style: TextStyle(fontSize: 10, letterSpacing: .8, fontWeight: FontWeight.w700, color: _micOn && !_muted ? _mint : Colors.white54))]));
  Widget _meter() => SizedBox(height: 42, width: double.infinity, child: CustomPaint(painter: _WavePainter(_level, _micOn && !_muted, _mint)));
  Widget _peerSection() => Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
    Row(children: [const Text('PEERS', style: TextStyle(fontSize: 11, letterSpacing: 1.6, fontWeight: FontWeight.w700, color: Colors.white60)), const SizedBox(width: 9), _countPill(_peers.length), const Spacer(), if (_peers.isNotEmpty) TextButton.icon(onPressed: () { for (final p in List<Map<String,dynamic>>.from(_peers)) { _removePeer('${p['address']}'); } }, icon: const Icon(Icons.link_off_rounded, size: 15), label: const Text('Disconnect all'))]),
    const SizedBox(height: 9), if (_peers.isEmpty) _emptyPeers() else ..._peers.map(_peerCard),
    const SizedBox(height: 12), _addPeerCard(),
  ]);
  Widget _emptyPeers() => Container(width: double.infinity, padding: const EdgeInsets.symmetric(horizontal: 19, vertical: 20), decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(19), border: Border.all(color: _line)), child: Row(children: [Container(width: 39, height: 39, decoration: BoxDecoration(color: Colors.white.withOpacity(.04), shape: BoxShape.circle), child: const Icon(Icons.person_add_alt_1_rounded, size: 18, color: Colors.white54)), const SizedBox(width: 13), const Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [Text('No one here yet', style: TextStyle(fontWeight: FontWeight.w600)), SizedBox(height: 3), Text('Add a person on the same local network.', style: TextStyle(fontSize: 11, color: Colors.white54))]))]));
  Widget _peerCard(Map<String, dynamic> p) {
    final address = '${p['address'] ?? 'unknown'}'; final rtt = (p['rtt_ms'] as num?)?.toDouble() ?? 0; final loss = (p['packet_loss_percent'] as num?)?.toDouble() ?? 0;
    final speaking = p['speaking'] == true; final connected = p['connected'] == true; final muted = p['muted'] == true;
    return Container(margin: const EdgeInsets.only(bottom: 9), padding: const EdgeInsets.all(15), decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(18), border: Border.all(color: speaking ? _mint.withOpacity(.45) : _line)), child: Row(children: [Container(width: 42, height: 42, decoration: BoxDecoration(shape: BoxShape.circle, color: speaking ? _mint.withOpacity(.13) : const Color(0xFF1D2934)), child: Icon(Icons.person_rounded, color: speaking ? _mint : Colors.white60)), const SizedBox(width: 12), Expanded(child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [Text(address, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13)), const SizedBox(height: 6), Wrap(spacing: 8, runSpacing: 5, crossAxisAlignment: WrapCrossAlignment.center, children: [_statusPill(speaking ? 'SPEAKING' : connected && muted ? 'MUTED' : connected ? 'CONNECTED' : 'WAITING', speaking ? _mint : connected ? const Color(0xFF8FA6B9) : Colors.orangeAccent), Text(rtt > 0 ? '${rtt.toStringAsFixed(0)} ms' : '— ms', style: const TextStyle(color: Colors.white60, fontSize: 11)), Text('${loss.toStringAsFixed(1)}% loss', style: const TextStyle(color: Colors.white38, fontSize: 10))])])), IconButton(tooltip: 'Disconnect', onPressed: () => _removePeer(address), icon: const Icon(Icons.close_rounded, color: Colors.white38, size: 18))]));
  }
  Widget _addPeerCard() => Container(padding: const EdgeInsets.all(15), decoration: BoxDecoration(color: const Color(0xFF0E141B), borderRadius: BorderRadius.circular(18), border: Border.all(color: _line)), child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [const Text('ADD A LAN PEER', style: TextStyle(fontWeight: FontWeight.w700, letterSpacing: 1.1, fontSize: 10, color: Colors.white60)), const SizedBox(height: 11), Row(children: [Expanded(child: TextField(controller: _address, keyboardType: TextInputType.url, autocorrect: false, enableSuggestions: false, onSubmitted: (_) => _addPeer(), decoration: const InputDecoration(hintText: '192.168.1.24:45890', prefixIcon: Icon(Icons.lan_outlined, size: 18)))), const SizedBox(width: 8), SizedBox(height: 50, child: FilledButton(onPressed: _addPeer, style: FilledButton.styleFrom(backgroundColor: _mint, foregroundColor: const Color(0xFF062218), padding: const EdgeInsets.symmetric(horizontal: 15)), child: const Icon(Icons.add_rounded)))]) ]));
  Widget _networkSection() => Container(padding: const EdgeInsets.all(17), decoration: BoxDecoration(color: _panel, borderRadius: BorderRadius.circular(18), border: Border.all(color: _line)), child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [const Text('YOUR LOCAL ADDRESS', style: TextStyle(fontWeight: FontWeight.w700, letterSpacing: 1.1, fontSize: 10, color: Colors.white60)), const SizedBox(height: 9), if (_localIps.isEmpty) const Text('Could not read network interfaces', style: TextStyle(color: Colors.white54, fontSize: 12)) else Wrap(spacing: 6, runSpacing: 6, children: _localIps.map((ip) => _statusPill('$ip:$_port', _mint)).toList()), const SizedBox(height: 14), Row(children: [const Icon(Icons.settings_ethernet_rounded, size: 17, color: Colors.white54), const SizedBox(width: 8), const Expanded(child: Text('Listen on UDP port', style: TextStyle(fontSize: 12, color: Colors.white70))), SizedBox(width: 90, child: TextField(controller: _portInput, keyboardType: TextInputType.number, textAlign: TextAlign.center, decoration: const InputDecoration(isDense: true, contentPadding: EdgeInsets.symmetric(vertical: 10)))), const SizedBox(width: 8), IconButton(tooltip: 'Apply port', onPressed: _changePort, icon: const Icon(Icons.check_circle_rounded, color: _mint)) ]), if (_inputDevices.isNotEmpty) ...[const SizedBox(height: 12), DropdownButtonFormField<InputDevice>(value: _selectedInput, isExpanded: true, decoration: const InputDecoration(labelText: 'Microphone input', isDense: true), items: [const DropdownMenuItem<InputDevice>(value: null, child: Text('System default')), ..._inputDevices.map((d) => DropdownMenuItem<InputDevice>(value: d, child: Text(d.label, overflow: TextOverflow.ellipsis)))], onChanged: (device) { if (_micOn) _stopMic(); setState(() => _selectedInput = device); })], const SizedBox(height: 4), Text('Let the other person know your IP and port. Both of you add each other.', style: TextStyle(color: Colors.white.withOpacity(.48), fontSize: 10, height: 1.4))]));
  Widget _footer() => Row(children: [Icon(Icons.hub_outlined, size: 14, color: Colors.white.withOpacity(.4)), const SizedBox(width: 7), Expanded(child: Text(_engineState, style: TextStyle(fontSize: 10, color: Colors.white.withOpacity(.45)))), const Text('24 kHz PCM · UDP · LAN ONLY', style: TextStyle(fontSize: 9, color: Colors.white38, letterSpacing: .7))]);
  Widget _errorCard(String text) => Container(padding: const EdgeInsets.all(14), decoration: BoxDecoration(color: const Color(0xFF321F1E), border: Border.all(color: const Color(0xFF6B3933)), borderRadius: BorderRadius.circular(14)), child: Row(children: [const Icon(Icons.warning_amber_rounded, color: Color(0xFFFFB59D)), const SizedBox(width: 10), Expanded(child: Text(text, style: const TextStyle(fontSize: 12, color: Color(0xFFFFD9CF))))]));
  Widget _statusPill(String label, Color color) => Container(padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 5), decoration: BoxDecoration(color: color.withOpacity(.10), borderRadius: BorderRadius.circular(20)), child: Text(label, overflow: TextOverflow.ellipsis, style: TextStyle(color: color, fontWeight: FontWeight.w700, fontSize: 9, letterSpacing: .4)));
  Widget _countPill(int n) => Container(padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3), decoration: BoxDecoration(color: Colors.white.withOpacity(.08), borderRadius: BorderRadius.circular(12)), child: Text('$n', style: const TextStyle(fontSize: 10, color: Colors.white70)));
}

class _WavePainter extends CustomPainter {
  _WavePainter(this.level, this.active, this.color); final double level; final bool active; final Color color;
  @override void paint(Canvas canvas, Size size) {
    final center = size.height / 2; final bars = (size.width / 6).floor();
    for (var i = 0; i < bars; i++) {
      final x = i * 6.0 + 1.5; final envelope = math.sin((i / bars) * math.pi).abs();
      final ripple = math.sin(i * .64 + DateTime.now().millisecondsSinceEpoch / 180).abs();
      final height = active ? 3 + envelope * (4 + level * 29) * (.35 + ripple * .65) : 3 + envelope * 4;
      final paint = Paint()..color = color.withOpacity(active ? .3 + level * .65 : .28)..strokeWidth = 2.5..strokeCap = StrokeCap.round;
      canvas.drawLine(Offset(x, center - height / 2), Offset(x, center + height / 2), paint);
    }
  }
  @override bool shouldRepaint(covariant _WavePainter old) => old.level != level || old.active != active;
}
