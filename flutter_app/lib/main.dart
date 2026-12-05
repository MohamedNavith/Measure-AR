import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

void main() => runApp(const MaterialApp(debugShowCheckedModeBanner: false, home: MeasureScreen()));
class MeasureScreen extends StatefulWidget {
  const MeasureScreen({super.key});
  @override
  State<MeasureScreen> createState() => _MeasureScreenState();
}
class _MeasureScreenState extends State<MeasureScreen> {
  MethodChannel? channel;
  StreamSubscription<dynamic>? subscription;
  bool ready = false, busy = false;
  String mode = 'distance', status = 'Move slowly to scan', result = '';
  Future<void> command(String name, [Object? args]) async {
    if (busy || channel == null) return;
    setState(() => busy = true);
    try { await channel!.invokeMethod<void>(name, args); }
    on PlatformException catch(e) { if(mounted) setState(() => status = e.message ?? 'AR unavailable'); }
    finally { if(mounted) setState(() => busy = false); }
  }
  void attach(int id) {
    channel = MethodChannel('measure_ar/control/$id');
    subscription = EventChannel('measure_ar/state/$id').receiveBroadcastStream().listen((event) {
      if (!mounted || event is! Map) return;
      setState(() { ready = event['ready'] == true; status = event['status']?.toString() ?? ''; result = event['result']?.toString() ?? ''; });
    }, onError: (Object e) { if(mounted) setState(() {ready=false; status=e.toString();}); });
  }
  @override
  void dispose() { subscription?.cancel(); super.dispose(); }
  @override
  Widget build(BuildContext context) => Scaffold(
    backgroundColor: Colors.black,
    body: Stack(fit: StackFit.expand, children: [
      AndroidView(viewType: 'measure_ar/native', onPlatformViewCreated: attach),
      IgnorePointer(child: Center(child: Icon(Icons.add, color: ready ? Colors.amber : Colors.white54, size: 32))),
      SafeArea(child: Column(children: [
        Padding(padding: const EdgeInsets.all(16), child: Material(color: Colors.black87, borderRadius: BorderRadius.circular(24), child: Padding(padding: const EdgeInsets.all(14), child: Text(status, style: const TextStyle(color: Colors.white))))),
        if(result.isNotEmpty) Text(result, style: const TextStyle(color: Colors.white, fontSize: 32, fontWeight: FontWeight.bold, shadows: [Shadow(blurRadius: 8)])),
        const Spacer(),
        SingleChildScrollView(scrollDirection: Axis.horizontal, child: Row(children: ['distance','rectangle','box','height','auto'].map((m) => Padding(padding: const EdgeInsets.all(4), child: ChoiceChip(label: Text(m), selected: mode==m, onSelected: busy ? null : (_) async { await command('mode',m); if(mounted) setState(()=>mode=m); }))).toList())),
        Padding(padding: const EdgeInsets.all(20), child: Row(mainAxisAlignment: MainAxisAlignment.spaceEvenly, children: [
          IconButton.filled(onPressed: busy ? null : ()=>command('undo'), icon: const Icon(Icons.undo)),
          FloatingActionButton(onPressed: ready && !busy ? ()=>command('add') : null, backgroundColor: ready ? Colors.amber : Colors.grey, child: const Icon(Icons.add, size: 36)),
          IconButton.filled(onPressed: busy ? null : ()=>command('clear'), icon: const Icon(Icons.delete_outline)),
        ]))
      ]))
    ]),
  );
}
