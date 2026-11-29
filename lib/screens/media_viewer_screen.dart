import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';

class MediaViewerScreen extends StatelessWidget {
  final String uri;
  final String path;
  final String name;
  final bool isVideo;
  final int width;
  final int height;

  const MediaViewerScreen({
    super.key,
    required this.uri,
    required this.path,
    required this.name,
    required this.isVideo,
    required this.width,
    required this.height,
  });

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
                padding: const EdgeInsets.symmetric(horizontal: 6),
                color: const Color(0xFF101316),
                child: Row(
                  children: [
                    IconButton(
                      icon: const Icon(Icons.arrow_back, size: 18),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                      onPressed: () => Navigator.of(context).pop(false),
                    ),
                    Expanded(
                      child: Text(
                        width > 0 && height > 0 ? '$name (${width}x$height)' : name,
                        style: const TextStyle(fontSize: 10),
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                    IconButton(
                      icon: const Icon(Icons.delete_outline, size: 18, color: Colors.redAccent),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                      onPressed: () async {
                        final ok = await HubBridge.instance.deleteMedia(uri);
                        if (context.mounted) {
                          Navigator.of(context).pop(ok);
                        }
                      },
                    ),
                  ],
                ),
              ),
              Expanded(
                child: isVideo
                    ? (defaultTargetPlatform == TargetPlatform.android
                        ? AndroidView(
                            viewType: 'flip_cover_hub/video_player',
                            creationParams: {'uri': uri},
                            creationParamsCodec: const StandardMessageCodec(),
                          )
                        : const Center(child: Text('Video Player')))
                    : InteractiveViewer(
                        minScale: 0.8,
                        maxScale: 5.0,
                        child: Center(
                          child: path.isNotEmpty && File(path).existsSync()
                              ? Image.file(File(path), fit: BoxFit.contain)
                              : const Icon(Icons.broken_image, size: 48, color: Colors.white54),
                        ),
                      ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
