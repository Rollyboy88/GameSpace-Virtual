import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

const MethodChannel _engine = MethodChannel('gamespace/engine');

const Color _bg = Color(0xFF0B0B12);
const Color _card = Color(0xFF141422);
const Color _accent = Color(0xFF8B5CF6);
const Color _accent2 = Color(0xFF22D3EE);

class AppEntry {
  final String name;
  final String packageName;

  const AppEntry({required this.name, required this.packageName});
}

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  SystemChrome.setSystemUIOverlayStyle(const SystemUiOverlayStyle(
    statusBarColor: Colors.transparent,
    statusBarIconBrightness: Brightness.light,
    systemNavigationBarColor: _bg,
    systemNavigationBarIconBrightness: Brightness.light,
  ));
  runApp(const GameSpaceRoot());
}

class GameSpaceRoot extends StatelessWidget {
  const GameSpaceRoot({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'GameSpace',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        useMaterial3: true,
        brightness: Brightness.dark,
        scaffoldBackgroundColor: _bg,
        colorScheme: ColorScheme.fromSeed(
          seedColor: _accent,
          brightness: Brightness.dark,
        ),
      ),
      home: const HomePage(),
    );
  }
}

class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> with WidgetsBindingObserver {
  final TextEditingController _searchController = TextEditingController();

  List<AppEntry> _phoneApps = [];
  List<AppEntry> _containerApps = [];
  Set<String> _containerSet = {};
  final Set<String> _busy = {};

  bool _loading = true;
  bool _storageOk = true;
  bool _overlayOk = true;
  bool _gmsSupported = false;
  bool _gmsInstalled = false;
  bool _importing = false;
  bool _gmsInstalling = false;
  int _sdk = 0;
  String? _error;
  int _tab = 0;
  String _query = '';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _engine.setMethodCallHandler((call) async {
      if (call.method == 'onHostResume') {
        await _checkPermission();
      }
      return null;
    });
    _loadAll();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _searchController.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _checkPermission();
    }
  }

  List<AppEntry> _parseApps(List<dynamic>? raw) {
    final out = <AppEntry>[];
    if (raw == null) return out;
    for (final item in raw) {
      if (item is Map) {
        final pkg = item['package']?.toString() ?? '';
        if (pkg.isEmpty) continue;
        final name = item['name']?.toString() ?? pkg;
        out.add(AppEntry(name: name, packageName: pkg));
      }
    }
    return out;
  }

  Future<void> _checkPermission() async {
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>('permissionStatus');
      if (!mounted || res == null) return;
      setState(() {
        _sdk = (res['sdk'] as num?)?.toInt() ?? 0;
        _storageOk = res['granted'] == true;
        _overlayOk = res['overlay'] == true;
      });
    } catch (_) {
      // ignore
    }
  }

  Future<void> _checkGms() async {
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>('gmsStatus');
      if (!mounted || res == null) return;
      setState(() {
        _gmsSupported = res['supported'] == true;
        _gmsInstalled = res['installed'] == true;
      });
    } catch (_) {
      // ignore
    }
  }

  Future<void> _loadAll({bool showLoader = true}) async {
    if (showLoader && mounted) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    await _checkPermission();
    await _checkGms();
    try {
      final phoneRaw = await _engine.invokeListMethod<dynamic>('phoneApps');
      final containerRaw = await _engine.invokeListMethod<dynamic>('containerApps');
      final phone = _parseApps(phoneRaw);
      final container = _parseApps(containerRaw);
      if (!mounted) return;
      setState(() {
        _phoneApps = phone;
        _containerApps = container;
        _containerSet = container.map((e) => e.packageName).toSet();
        _error = null;
      });
    } on PlatformException catch (e) {
      if (!mounted) return;
      setState(() => _error = e.message ?? e.code);
    } catch (e) {
      if (!mounted) return;
      setState(() => _error = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _reloadContainer() async {
    try {
      final raw = await _engine.invokeListMethod<dynamic>('containerApps');
      final parsed = _parseApps(raw);
      if (!mounted) return;
      setState(() {
        _containerApps = parsed;
        _containerSet = parsed.map((e) => e.packageName).toSet();
      });
    } catch (_) {
      // ignore
    }
  }

  void _toast(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(message),
        behavior: SnackBarBehavior.floating,
        duration: const Duration(seconds: 3),
      ),
    );
  }

  Future<void> _addToContainer(AppEntry app) async {
    if (_busy.contains(app.packageName)) return;
    setState(() => _busy.add(app.packageName));
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>(
        'addToContainer',
        {'package': app.packageName},
      );
      final ok = res?['success'] == true;
      final msg = res?['message']?.toString() ?? (ok ? 'Added' : 'Failed');
      _toast(ok ? '${app.name} container me add ho gaya' : '${app.name}: $msg');
      if (ok) await _reloadContainer();
    } on PlatformException catch (e) {
      _toast('${app.name}: ${e.message ?? e.code}');
    } finally {
      if (mounted) setState(() => _busy.remove(app.packageName));
    }
  }

  Future<void> _removeFromContainer(AppEntry app) async {
    if (_busy.contains(app.packageName)) return;
    final sure = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        backgroundColor: _card,
        title: const Text('Remove app?'),
        content: Text('${app.name} ko container se remove karna hai? Iska virtual data bhi delete ho jayega.'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Remove'),
          ),
        ],
      ),
    );
    if (sure != true) return;
    setState(() => _busy.add(app.packageName));
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>(
        'removeFromContainer',
        {'package': app.packageName},
      );
      final ok = res?['success'] == true;
      _toast(ok ? '${app.name} remove ho gaya' : (res?['message']?.toString() ?? 'Remove failed'));
      await _reloadContainer();
    } on PlatformException catch (e) {
      _toast('${app.name}: ${e.message ?? e.code}');
    } finally {
      if (mounted) setState(() => _busy.remove(app.packageName));
    }
  }

  Future<void> _launchApp(AppEntry app) async {
    try {
      final ok = await _engine.invokeMethod<bool>('launchApp', {'package': app.packageName});
      if (ok != true) _toast('${app.name} launch nahi ho paya');
    } on PlatformException catch (e) {
      _toast('${app.name}: ${e.message ?? e.code}');
    }
  }

  Future<void> _requestPermission(String type) async {
    try {
      await _engine.invokeMethod('requestPermission', {'type': type});
    } catch (_) {
      // ignore
    }
  }

  Future<void> _importPackage() async {
    if (_importing) return;
    setState(() => _importing = true);
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>('importPackage');
      if (res == null || res['cancelled'] == true) return;
      final ok = res['success'] == true;
      final msg = res['message']?.toString() ?? (ok ? 'Added' : 'Failed');
      _toast(ok ? 'Container me add ho gaya' : 'Import: $msg');
      if (ok) await _loadAll(showLoader: false);
    } on PlatformException catch (e) {
      _toast('Import: ${e.message ?? e.code}');
    } catch (e) {
      _toast('Import: $e');
    } finally {
      if (mounted) setState(() => _importing = false);
    }
  }

  Future<void> _installGms() async {
    if (_gmsInstalling) return;
    setState(() => _gmsInstalling = true);
    try {
      final res = await _engine.invokeMapMethod<String, dynamic>('installGms');
      final ok = res?['success'] == true;
      final msg = res?['message']?.toString() ?? (ok ? 'GMS installed' : 'GMS install failed');
      _toast(msg);
      await _checkGms();
      if (ok) await _loadAll(showLoader: false);
    } on PlatformException catch (e) {
      _toast('GMS: ${e.message ?? e.code}');
    } finally {
      if (mounted) setState(() => _gmsInstalling = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final q = _query.trim().toLowerCase();
    final filtered = q.isEmpty
        ? _phoneApps
        : _phoneApps
            .where((a) =>
                a.name.toLowerCase().contains(q) || a.packageName.toLowerCase().contains(q))
            .toList();

    return Scaffold(
      backgroundColor: _bg,
      body: SafeArea(
        child: Column(
          children: [
            _buildHeader(),
            if (!_storageOk || !_overlayOk) _buildPermissionPanel(),
            _buildTabs(),
            Expanded(
              child: _loading
                  ? const Center(child: CircularProgressIndicator())
                  : (_tab == 0 ? _buildPhoneTab(filtered) : _buildContainerTab()),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildHeader() {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 12, 10, 8),
      child: Row(
        children: [
          Container(
            width: 42,
            height: 42,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(13),
              gradient: const LinearGradient(
                colors: [_accent, _accent2],
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
              ),
              boxShadow: [
                BoxShadow(
                  color: _accent.withValues(alpha: 0.35),
                  blurRadius: 16,
                  offset: const Offset(0, 4),
                ),
              ],
            ),
            child: const Icon(Icons.layers_rounded, color: Colors.white, size: 24),
          ),
          const SizedBox(width: 12),
          const Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  'GameSpace',
                  style: TextStyle(
                    fontSize: 20,
                    fontWeight: FontWeight.w800,
                    letterSpacing: 0.2,
                  ),
                ),
                SizedBox(height: 2),
                Text(
                  'Virtual Container  •  No Root',
                  style: TextStyle(fontSize: 12, color: Colors.white54),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: 'Import APK / APKS',
            onPressed: _importing ? null : _importPackage,
            icon: _importing
                ? const SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(strokeWidth: 2.2, color: _accent2),
                  )
                : const Icon(Icons.file_upload_outlined),
          ),
          IconButton(
            tooltip: 'Refresh',
            onPressed: _loading ? null : () => _loadAll(showLoader: false),
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
    );
  }

  Widget _buildPermissionPanel() {
    final items = <Widget>[];
    if (!_storageOk) {
      items.add(_permissionRow(
        icon: Icons.folder_special_outlined,
        title: _sdk >= 30 ? 'All Files Access chahiye' : 'Storage permission chahiye',
        subtitle: 'Virtual apps ke data ke liye zaruri hai',
        onGrant: () => _requestPermission('storage'),
      ));
    }
    if (!_overlayOk) {
      items.add(_permissionRow(
        icon: Icons.layers_outlined,
        title: 'Display over other apps',
        subtitle: 'Game ke upar GameGuardian ka menu dikhane ke liye',
        onGrant: () => _requestPermission('overlay'),
      ));
    }
    return Container(
      margin: const EdgeInsets.fromLTRB(14, 4, 14, 8),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: const Color(0xFF1A1428),
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: _accent.withValues(alpha: 0.45)),
      ),
      child: Column(children: items),
    );
  }

  Widget _permissionRow({
    required IconData icon,
    required String title,
    required String subtitle,
    required VoidCallback onGrant,
  }) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(
        children: [
          Icon(icon, color: _accent2, size: 22),
          const SizedBox(width: 10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 13)),
                Text(subtitle, style: const TextStyle(color: Colors.white54, fontSize: 11)),
              ],
            ),
          ),
          FilledButton(
            onPressed: onGrant,
            style: FilledButton.styleFrom(
              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
              minimumSize: const Size(0, 34),
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
            ),
            child: const Text('Grant', style: TextStyle(fontSize: 12)),
          ),
        ],
      ),
    );
  }

  Widget _buildTabs() {
    return Container(
      margin: const EdgeInsets.fromLTRB(14, 6, 14, 8),
      padding: const EdgeInsets.all(4),
      decoration: BoxDecoration(
        color: _card,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Row(
        children: [
          _tabButton(0, 'Phone Apps', _phoneApps.length),
          _tabButton(1, 'Container', _containerApps.length),
        ],
      ),
    );
  }

  Widget _tabButton(int index, String label, int count) {
    final selected = _tab == index;
    return Expanded(
      child: GestureDetector(
        onTap: () => setState(() => _tab = index),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 180),
          padding: const EdgeInsets.symmetric(vertical: 10),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(11),
            gradient: selected
                ? const LinearGradient(colors: [_accent, Color(0xFF6D28D9)])
                : null,
          ),
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              Text(
                label,
                style: TextStyle(
                  fontWeight: FontWeight.w700,
                  fontSize: 13,
                  color: selected ? Colors.white : Colors.white60,
                ),
              ),
              const SizedBox(width: 6),
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                decoration: BoxDecoration(
                  color: selected ? Colors.white24 : Colors.white10,
                  borderRadius: BorderRadius.circular(20),
                ),
                child: Text(
                  '$count',
                  style: TextStyle(
                    fontSize: 11,
                    fontWeight: FontWeight.w700,
                    color: selected ? Colors.white : Colors.white54,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildPhoneTab(List<AppEntry> filtered) {
    return Column(
      children: [
        if (_error != null)
          Container(
            margin: const EdgeInsets.fromLTRB(14, 0, 14, 8),
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(
              color: Colors.red.withValues(alpha: 0.12),
              borderRadius: BorderRadius.circular(12),
            ),
            child: Row(
              children: [
                const Icon(Icons.error_outline, color: Colors.redAccent, size: 18),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    _error!,
                    style: const TextStyle(color: Colors.redAccent, fontSize: 12),
                  ),
                ),
                TextButton(
                  onPressed: () => _loadAll(),
                  child: const Text('Retry'),
                ),
              ],
            ),
          ),
        Padding(
          padding: const EdgeInsets.fromLTRB(14, 0, 14, 8),
          child: TextField(
            controller: _searchController,
            onChanged: (v) => setState(() => _query = v),
            style: const TextStyle(fontSize: 14),
            decoration: InputDecoration(
              hintText: 'Search apps...',
              hintStyle: const TextStyle(color: Colors.white38, fontSize: 14),
              prefixIcon: const Icon(Icons.search_rounded, color: Colors.white38, size: 20),
              suffixIcon: _query.isEmpty
                  ? null
                  : IconButton(
                      icon: const Icon(Icons.close_rounded, size: 18, color: Colors.white38),
                      onPressed: () {
                        _searchController.clear();
                        setState(() => _query = '');
                      },
                    ),
              filled: true,
              fillColor: _card,
              contentPadding: const EdgeInsets.symmetric(vertical: 0),
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(14),
                borderSide: BorderSide.none,
              ),
            ),
          ),
        ),
        Expanded(
          child: RefreshIndicator(
            onRefresh: () => _loadAll(showLoader: false),
            child: filtered.isEmpty
                ? ListView(
                    physics: const AlwaysScrollableScrollPhysics(),
                    children: [
                      const SizedBox(height: 80),
                      Icon(Icons.apps_outlined, size: 52, color: Colors.white.withValues(alpha: 0.18)),
                      const SizedBox(height: 12),
                      const Center(
                        child: Text(
                          'Koi app nahi mila',
                          style: TextStyle(color: Colors.white54, fontSize: 14),
                        ),
                      ),
                    ],
                  )
                : ListView.builder(
                    physics: const AlwaysScrollableScrollPhysics(),
                    padding: const EdgeInsets.only(bottom: 24),
                    itemCount: filtered.length,
                    itemBuilder: (ctx, i) => _buildPhoneTile(filtered[i]),
                  ),
          ),
        ),
      ],
    );
  }

  Widget _buildPhoneTile(AppEntry app) {
    final added = _containerSet.contains(app.packageName);
    final busy = _busy.contains(app.packageName);
    return Container(
      margin: const EdgeInsets.symmetric(horizontal: 14, vertical: 4),
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
      decoration: BoxDecoration(
        color: _card,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: Colors.white.withValues(alpha: 0.05)),
      ),
      child: Row(
        children: [
          _avatar(app.name),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  app.name,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14),
                ),
                const SizedBox(height: 2),
                Text(
                  app.packageName,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: Colors.white38, fontSize: 11),
                ),
              ],
            ),
          ),
          const SizedBox(width: 8),
          if (busy)
            const SizedBox(
              width: 26,
              height: 26,
              child: CircularProgressIndicator(strokeWidth: 2.4, color: _accent2),
            )
          else if (added)
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
              decoration: BoxDecoration(
                color: const Color(0xFF10B981).withValues(alpha: 0.15),
                borderRadius: BorderRadius.circular(10),
              ),
              child: const Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(Icons.check_circle_rounded, color: Color(0xFF34D399), size: 15),
                  SizedBox(width: 4),
                  Text(
                    'Added',
                    style: TextStyle(
                      color: Color(0xFF34D399),
                      fontSize: 12,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ],
              ),
            )
          else
            FilledButton(
              onPressed: () => _addToContainer(app),
              style: FilledButton.styleFrom(
                backgroundColor: _accent,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                minimumSize: const Size(0, 34),
                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
              ),
              child: const Text('Add', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700)),
            ),
        ],
      ),
    );
  }

  Widget _buildContainerTab() {
    return Column(
      children: [
        Container(
          margin: const EdgeInsets.fromLTRB(14, 0, 14, 8),
          padding: const EdgeInsets.fromLTRB(12, 10, 12, 10),
          decoration: BoxDecoration(
            color: _card,
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: Colors.white.withValues(alpha: 0.05)),
          ),
          child: Row(
            children: [
              Expanded(
                child: FilledButton.icon(
                  onPressed: _importing ? null : _importPackage,
                  icon: _importing
                      ? const SizedBox(
                          width: 16,
                          height: 16,
                          child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white),
                        )
                      : const Icon(Icons.file_upload_outlined, size: 18),
                  label: const Text('Import APK / APKS', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700)),
                  style: FilledButton.styleFrom(
                    backgroundColor: _accent,
                    foregroundColor: Colors.white,
                    minimumSize: const Size(0, 38),
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                  ),
                ),
              ),
              if (_gmsSupported && !_gmsInstalled) ...[
                const SizedBox(width: 8),
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: _gmsInstalling ? null : _installGms,
                    icon: _gmsInstalling
                        ? const SizedBox(
                            width: 16,
                            height: 16,
                            child: CircularProgressIndicator(strokeWidth: 2, color: _accent2),
                          )
                        : const Icon(Icons.cloud_download_outlined, size: 18),
                    label: const Text('Install GMS', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700)),
                    style: OutlinedButton.styleFrom(
                      foregroundColor: _accent2,
                      side: BorderSide(color: _accent2.withValues(alpha: 0.5)),
                      minimumSize: const Size(0, 38),
                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                      tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                    ),
                  ),
                ),
              ] else if (_gmsInstalled)
                Container(
                  margin: const EdgeInsets.only(left: 8),
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                  decoration: BoxDecoration(
                    color: const Color(0xFF10B981).withValues(alpha: 0.14),
                    borderRadius: BorderRadius.circular(11),
                  ),
                  child: const Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(Icons.check_circle_rounded, color: Color(0xFF34D399), size: 15),
                      SizedBox(width: 4),
                      Text(
                        'GMS Ready',
                        style: TextStyle(color: Color(0xFF34D399), fontSize: 12, fontWeight: FontWeight.w600),
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
        Container(
          margin: const EdgeInsets.fromLTRB(14, 0, 14, 8),
          padding: const EdgeInsets.all(14),
          decoration: BoxDecoration(
            color: _card,
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: Colors.white.withValues(alpha: 0.05)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Row(
                children: [
                  Icon(Icons.tips_and_updates_outlined, color: _accent2, size: 18),
                  SizedBox(width: 8),
                  Text(
                    'Kaise use karein',
                    style: TextStyle(fontWeight: FontWeight.w700, fontSize: 13),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              _stepText('1', 'GameGuardian aur game phone me normal install karo'),
              _stepText('2', 'Phone Apps tab se dono ko container me Add karo'),
              _stepText('3', 'Container me pehle GameGuardian open karo, phir game'),
              _stepText('4', 'Game ke upar GG menu ke liye Overlay permission do'),
              _stepText('5', 'Split APK ho to .apks bundle import karo'),
            ],
          ),
        ),
        Expanded(
          child: RefreshIndicator(
            onRefresh: _reloadContainer,
            child: _containerApps.isEmpty
                ? ListView(
                    physics: const AlwaysScrollableScrollPhysics(),
                    children: [
                      const SizedBox(height: 50),
                      Icon(
                        Icons.inventory_2_outlined,
                        size: 52,
                        color: Colors.white.withValues(alpha: 0.18),
                      ),
                      const SizedBox(height: 12),
                      const Center(
                        child: Text(
                          'Container khali hai',
                          style: TextStyle(color: Colors.white70, fontSize: 15, fontWeight: FontWeight.w600),
                        ),
                      ),
                      const SizedBox(height: 4),
                      const Center(
                        child: Text(
                          'Phone Apps tab se apps add karo',
                          style: TextStyle(color: Colors.white38, fontSize: 12),
                        ),
                      ),
                      const SizedBox(height: 14),
                      Center(
                        child: TextButton(
                          onPressed: () => setState(() => _tab = 0),
                          child: const Text('Phone Apps kholo'),
                        ),
                      ),
                    ],
                  )
                : ListView.builder(
                    physics: const AlwaysScrollableScrollPhysics(),
                    padding: const EdgeInsets.only(bottom: 24),
                    itemCount: _containerApps.length,
                    itemBuilder: (ctx, i) => _buildContainerTile(_containerApps[i]),
                  ),
          ),
        ),
      ],
    );
  }

  Widget _stepText(String n, String text) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 5),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            width: 18,
            height: 18,
            alignment: Alignment.center,
            decoration: BoxDecoration(
              color: _accent.withValues(alpha: 0.25),
              shape: BoxShape.circle,
            ),
            child: Text(
              n,
              style: const TextStyle(fontSize: 10, fontWeight: FontWeight.w700, color: _accent2),
            ),
          ),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              text,
              style: const TextStyle(fontSize: 12, color: Colors.white60, height: 1.35),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildContainerTile(AppEntry app) {
    final busy = _busy.contains(app.packageName);
    return Container(
      margin: const EdgeInsets.symmetric(horizontal: 14, vertical: 4),
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
      decoration: BoxDecoration(
        color: _card,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: Colors.white.withValues(alpha: 0.05)),
      ),
      child: Row(
        children: [
          _avatar(app.name),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  app.name,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14),
                ),
                const SizedBox(height: 2),
                Text(
                  app.packageName,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(color: Colors.white38, fontSize: 11),
                ),
              ],
            ),
          ),
          const SizedBox(width: 6),
          if (busy)
            const SizedBox(
              width: 26,
              height: 26,
              child: CircularProgressIndicator(strokeWidth: 2.4, color: _accent2),
            )
          else ...[
            FilledButton.icon(
              onPressed: () => _launchApp(app),
              icon: const Icon(Icons.play_arrow_rounded, size: 17),
              label: const Text('Open', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700)),
              style: FilledButton.styleFrom(
                backgroundColor: _accent,
                foregroundColor: Colors.white,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                minimumSize: const Size(0, 34),
                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
              ),
            ),
            IconButton(
              tooltip: 'Remove',
              onPressed: () => _removeFromContainer(app),
              icon: const Icon(Icons.delete_outline_rounded, color: Colors.white38, size: 20),
              visualDensity: VisualDensity.compact,
            ),
          ],
        ],
      ),
    );
  }

  Widget _avatar(String name) {
    const palette = [
      Color(0xFF8B5CF6),
      Color(0xFF06B6D4),
      Color(0xFFF59E0B),
      Color(0xFFEC4899),
      Color(0xFF10B981),
      Color(0xFF3B82F6),
      Color(0xFFEF4444),
    ];
    final color = palette[name.hashCode.abs() % palette.length];
    final letter = name.trim().isEmpty ? '?' : name.trim()[0].toUpperCase();
    return Container(
      width: 40,
      height: 40,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.22),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: color.withValues(alpha: 0.35)),
      ),
      child: Text(
        letter,
        style: TextStyle(color: color, fontWeight: FontWeight.w800, fontSize: 17),
      ),
    );
  }
}
