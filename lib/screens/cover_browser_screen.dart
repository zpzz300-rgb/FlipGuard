import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

class CoverBrowserScreen extends StatefulWidget {
  final String initialUrl;

  const CoverBrowserScreen({super.key, required this.initialUrl});

  @override
  State<CoverBrowserScreen> createState() => _CoverBrowserScreenState();
}

class _CoverBrowserScreenState extends State<CoverBrowserScreen> {
  MethodChannel? _channel;
  String _currentUrl = '';
  int _progress = 0;

  @override
  void initState() {
    super.initState();
    _currentUrl = widget.initialUrl;
  }

  void _onCreated(int id) {
    _channel = MethodChannel('flip_cover_hub/webview_$id');
    _channel?.setMethodCallHandler((call) async {
      if (!mounted) return;
      if (call.method == 'onUrlChanged') {
        final args = Map<String, dynamic>.from(call.arguments as Map);
        setState(() => _currentUrl = (args['url'] as String?) ?? _currentUrl);
      } else if (call.method == 'onProgress') {
        final args = Map<String, dynamic>.from(call.arguments as Map);
        setState(() => _progress = (args['progress'] as int?) ?? 0);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        backgroundColor: Colors.black,
        body: SafeArea(
          child: Column(
            children: [
              Container(
                height: 40,
                color: const Color(0xFF101316),
                padding: const EdgeInsets.symmetric(horizontal: 4),
                child: Row(
                  children: [
                    IconButton(
                      icon: const Icon(Icons.close, size: 18),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                      onPressed: () => Navigator.of(context).pop(),
                    ),
                    IconButton(
                      icon: const Icon(Icons.arrow_forward, size: 18),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                      onPressed: () => _channel?.invokeMethod('goBack'),
                    ),
                    Expanded(
                      child: Text(
                        _currentUrl,
                        style: const TextStyle(fontSize: 10, color: Colors.white70),
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                    IconButton(
                      icon: const Icon(Icons.refresh, size: 18),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 30, minHeight: 30),
                      onPressed: () => _channel?.invokeMethod('reload'),
                    ),
                  ],
                ),
              ),
              if (_progress > 0 && _progress < 100)
                LinearProgressIndicator(value: _progress / 100.0, minHeight: 2),
              Expanded(
                child: defaultTargetPlatform == TargetPlatform.android
                    ? AndroidView(
                        viewType: 'flip_cover_hub/webview',
                        creationParams: {'url': widget.initialUrl},
                        creationParamsCodec: const StandardMessageCodec(),
                        onPlatformViewCreated: _onCreated,
                      )
                    : Center(child: Text(_currentUrl)),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
