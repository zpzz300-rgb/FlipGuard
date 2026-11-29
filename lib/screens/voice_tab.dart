import 'dart:async';
import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';

class VoiceTab extends StatefulWidget {
  const VoiceTab({super.key});

  @override
  State<VoiceTab> createState() => _VoiceTabState();
}

class _VoiceTabState extends State<VoiceTab> {
  final _bridge = HubBridge.instance;
  StreamSubscription<Map<String, dynamic>>? _sub;

  bool _isRecording = false;
  int _seconds = 0;
  double _amplitude = 0.0;
  String? _playingUri;
  List<Map<String, dynamic>> _items = [];

  @override
  void initState() {
    super.initState();
    _loadList();
    _sub = _bridge.events.listen((event) {
      if (!mounted) return;
      final type = event['type'];
      if (type == 'voice_tick') {
        setState(() {
          _isRecording = event['isRecording'] == true;
          _seconds = (event['seconds'] as int?) ?? 0;
          _amplitude = ((event['amplitude'] as num?) ?? 0.0).toDouble();
        });
      } else if (type == 'voice_play_done') {
        setState(() => _playingUri = null);
      }
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  Future<void> _loadList() async {
    final list = await _bridge.listVoice();
    if (mounted) setState(() => _items = list);
  }

  Future<void> _toggleRecord() async {
    if (_isRecording) {
      await _bridge.stopVoice();
      await _loadList();
    } else {
      final res = await _bridge.startVoice();
      if (res['ok'] == true) {
        setState(() => _isRecording = true);
      }
    }
  }

  String _fmt(int sec) {
    final m = (sec ~/ 60).toString().padLeft(2, '0');
    final s = (sec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.all(8),
      child: Column(
        children: [
          // Recorder Box
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
            decoration: BoxDecoration(
              color: Colors.white10,
              borderRadius: BorderRadius.circular(16),
              border: Border.all(
                color: _isRecording ? Colors.redAccent : Colors.white24,
              ),
            ),
            child: Row(
              children: [
                GestureDetector(
                  onTap: _toggleRecord,
                  child: Container(
                    width: 48,
                    height: 48,
                    decoration: BoxDecoration(
                      color: _isRecording ? Colors.redAccent : Colors.tealAccent,
                      shape: BoxShape.circle,
                    ),
                    child: Icon(
                      _isRecording ? Icons.stop : Icons.mic,
                      color: Colors.black,
                      size: 26,
                    ),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        _isRecording ? 'جاري التسجيل  ${_fmt(_seconds)}' : 'تسجيل صوتي جديد',
                        style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                      ),
                      const SizedBox(height: 6),
                      LinearProgressIndicator(
                        value: _isRecording ? _amplitude.clamp(0.05, 1.0) : 0.0,
                        minHeight: 6,
                        borderRadius: BorderRadius.circular(4),
                        color: Colors.redAccent,
                        backgroundColor: Colors.white12,
                      ),
                    ],
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          Expanded(
            child: _items.isEmpty
                ? const Center(
                    child: Text(
                      'لا توجد تسجيلات بعد (تُحفظ في Music/Recordings)',
                      style: TextStyle(fontSize: 11, color: Colors.white60),
                      textAlign: TextAlign.center,
                    ),
                  )
                : ListView.builder(
                    itemCount: _items.length,
                    itemBuilder: (ctx, i) {
                      final item = _items[i];
                      final uri = (item['uri'] as String?) ?? '';
                      final name = (item['name'] as String?) ?? 'تسجيل';
                      final durSec = (((item['durationMs'] as num?) ?? 0) / 1000).round();
                      final isPlaying = _playingUri == uri;
                      return ListTile(
                        dense: true,
                        contentPadding: const EdgeInsets.symmetric(horizontal: 6),
                        leading: IconButton(
                          icon: Icon(
                            isPlaying ? Icons.stop_circle : Icons.play_circle,
                            color: Colors.tealAccent,
                          ),
                          onPressed: () async {
                            final started = await _bridge.playOrStopVoice(uri);
                            setState(() => _playingUri = started ? uri : null);
                          },
                        ),
                        title: Text(name, style: const TextStyle(fontSize: 11), overflow: TextOverflow.ellipsis),
                        trailing: Text(_fmt(durSec), style: const TextStyle(fontSize: 11, color: Colors.white60)),
                      );
                    },
                  ),
          ),
        ],
      ),
    );
  }
}
