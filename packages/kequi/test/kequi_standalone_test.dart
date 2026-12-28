import 'package:flutter/gestures.dart' show PointerScrollEvent;
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:kequi/kequi.dart';

void main() {
  testWidgets(
    'loadKequiShader and static shader loaders resolve in standalone package',
    (tester) async {
      final program = await loadKequiShader('shaders/smooth_fade.frag');
      expect(program, isNotNull);

      await SmoothFade.load();
      await FloatingBar.load();
      await LiquidWave.loadShaders();
      await LiquidBud.load();
    },
  );

  testWidgets(
    'KequiBottomNav supports dynamic destinations and tap selection',
    (tester) async {
      var tapped = -1;
      final destinations = const [
        KequiNavDestination(icon: Icons.home_rounded, label: 'Home'),
        KequiNavDestination(
          icon: Icons.explore_rounded,
          label: 'Explore',
          badge: true,
        ),
        KequiNavDestination(icon: Icons.favorite_rounded, label: 'Saved'),
        KequiNavDestination(icon: Icons.settings_rounded, label: 'Settings'),
      ];

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: const SizedBox.expand(),
            bottomNavigationBar: KequiBottomNav(
              index: 0,
              destinations: destinations,
              onTap: (i) => tapped = i,
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('Home'), findsOneWidget);
      await tester.tap(find.byIcon(Icons.favorite_rounded));
      await tester.pumpAndSettle();
      expect(tapped, 2);
    },
  );

  testWidgets('KequiLiquidBottomNav handles 4 destinations safely', (
    tester,
  ) async {
    var selected = 0;
    final destinations = const [
      KequiNavDestination(icon: Icons.dns_rounded, label: 'A'),
      KequiNavDestination(icon: Icons.public_rounded, label: 'B'),
      KequiNavDestination(icon: Icons.tune_rounded, label: 'C'),
      KequiNavDestination(icon: Icons.info_rounded, label: 'D'),
    ];

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: const SizedBox.expand(),
          bottomNavigationBar: KequiLiquidBottomNav(
            index: selected,
            destinations: destinations,
            style: LiquidBarStyle.mainland,
            onTap: (i) => selected = i,
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('A'), findsOneWidget);
    await tester.tap(find.byIcon(Icons.info_rounded));
    await tester.pumpAndSettle();
    expect(selected, 3);
  });

  testWidgets(
    'KequiNavRail, ExpressivePage, ExpressiveGroup, LiquidToastHost, SmoothScroll, ShapeLoadingIndicator mount standalone',
    (tester) async {
      var railTapped = -1;
      await tester.pumpWidget(
        MaterialApp(
          home: LiquidToastHost(
            child: Row(
              children: [
                KequiNavRail(
                  index: 0,
                  destinations: const [
                    KequiNavDestination(icon: Icons.star_rounded, label: 'One'),
                    KequiNavDestination(icon: Icons.bolt_rounded, label: 'Two'),
                  ],
                  onTap: (i) => railTapped = i,
                ),
                Expanded(
                  child: SmoothScroll(
                    builder: (_, _) => ExpressivePage(
                      title: 'Demo',
                      largeTitle: false,
                      children: [
                        ExpressiveGroup(
                          children: [
                            ExpressiveActionTile(
                              icon: Icons.tune_rounded,
                              title: 'Action',
                              onTap: () {},
                            ),
                          ],
                        ),
                        const SizedBox(height: 12),
                        const Center(child: ShapeLoadingIndicator()),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      );
      await tester.pump(const Duration(milliseconds: 50));

      expect(find.text('Demo'), findsOneWidget);
      expect(find.text('Action'), findsOneWidget);
      expect(find.byType(ShapeLoadingIndicator), findsOneWidget);

      await tester.tap(find.text('Two'));
      await tester.pump(const Duration(milliseconds: 400));
      expect(railTapped, 1);

      LiquidToast.show(const LiquidToast(message: Text('Hello kequi')));
      await tester.pump(const Duration(milliseconds: 250));
      expect(find.text('Hello kequi'), findsOneWidget);

      LiquidToast.hide();
      await tester.pump(const Duration(milliseconds: 700));
    },
  );

  testWidgets(
    'ExpressiveSwitchTile toggles on tap and respects disabled state',
    (tester) async {
      var value = false;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: StatefulBuilder(
              builder: (context, setState) => ExpressiveGroup(
                children: [
                  ExpressiveSwitchTile(
                    icon: Icons.bolt_rounded,
                    title: 'Enabled tile',
                    subtitle: 'Sub',
                    value: value,
                    onChanged: (v) => setState(() => value = v),
                  ),
                  const ExpressiveSwitchTile(
                    icon: Icons.block_rounded,
                    title: 'Disabled tile',
                    value: false,
                    onChanged: null,
                  ),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(value, isFalse);
      await tester.tap(find.text('Enabled tile'));
      await tester.pumpAndSettle();
      expect(value, isTrue);

      await tester.tap(find.text('Disabled tile'));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('KequiHorizontalStrip scrolls horizontally on mouse wheel', (
    tester,
  ) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SizedBox(
            width: 240,
            child: KequiHorizontalStrip(
              height: 60,
              itemCount: 15,
              itemBuilder: (_, i) =>
                  SizedBox(width: 80, child: Center(child: Text('Item $i'))),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    final list = tester.widget<ListView>(find.byType(ListView));
    final controller = list.controller!;
    expect(controller.offset, 0);

    final center = tester.getCenter(find.byType(KequiHorizontalStrip));
    tester.binding.handlePointerEvent(
      PointerScrollEvent(position: center, scrollDelta: const Offset(0, 120)),
    );
    await tester.pumpAndSettle();
    expect(controller.offset, greaterThan(0));
  });

  testWidgets('KequiLazyLoader defers build and honors keepAlive', (
    tester,
  ) async {
    var built = 0;

    Widget buildHarness({required bool active, required bool keepAlive}) =>
        MaterialApp(
          home: KequiLazyLoader(
            active: active,
            keepAlive: keepAlive,
            placeholder: const Text('Placeholder'),
            builder: (_) {
              built++;
              return const Text('Loaded');
            },
          ),
        );

    await tester.pumpWidget(buildHarness(active: false, keepAlive: false));
    expect(built, 0);
    expect(find.text('Placeholder'), findsOneWidget);
    expect(find.text('Loaded', skipOffstage: false), findsNothing);

    await tester.pumpWidget(buildHarness(active: true, keepAlive: false));
    expect(built, 1);
    expect(find.text('Loaded'), findsOneWidget);

    await tester.pumpWidget(buildHarness(active: false, keepAlive: false));
    expect(find.text('Placeholder'), findsOneWidget);
    expect(find.text('Loaded', skipOffstage: false), findsNothing);

    await tester.pumpWidget(buildHarness(active: true, keepAlive: true));
    expect(built, 2);
    expect(find.text('Loaded'), findsOneWidget);

    await tester.pumpWidget(buildHarness(active: false, keepAlive: true));
    expect(find.text('Loaded', skipOffstage: false), findsOneWidget);
    final loaded = tester.element(find.text('Loaded', skipOffstage: false));
    expect(TickerMode.valuesOf(loaded).enabled, isFalse);
  });

  testWidgets(
    'ShapeLoadingIndicator repaints frames without scheduling widget rebuilds',
    (tester) async {
      await tester.pumpWidget(
        const MaterialApp(home: Center(child: ShapeLoadingIndicator())),
      );
      await tester.pump();

      expect(
        find.descendant(
          of: find.byType(ShapeLoadingIndicator),
          matching: find.byType(AnimatedBuilder),
        ),
        findsNothing,
      );

      var scheduledBuilds = 0;
      final owner = tester.binding.buildOwner!;
      final prev = owner.onBuildScheduled;
      owner.onBuildScheduled = () {
        scheduledBuilds++;
        prev?.call();
      };
      try {
        for (var i = 0; i < 8; i++) {
          await tester.pump(const Duration(milliseconds: 100));
        }
        expect(scheduledBuilds, 0);
      } finally {
        owner.onBuildScheduled = prev;
      }
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets(
    'ExpressiveGroup stretches all ExpressiveGroupTile children to full group width',
    (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: Center(
              child: SizedBox(
                width: 320,
                child: ExpressiveGroup(
                  children: [
                    ExpressiveGroupTile(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          const Text('Grace window'),
                          Wrap(
                            spacing: 8,
                            children: [
                              ExpressiveToggleButton(
                                selected: true,
                                label: '0 ms',
                                onPressed: () {},
                              ),
                              ExpressiveToggleButton(
                                selected: false,
                                label: '3000 ms',
                                onPressed: () {},
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                    const ExpressiveGroupTile(child: Text('Narrow text')),
                    ExpressiveSwitchTile(
                      icon: Icons.contrast_rounded,
                      title: 'AMOLED Pure Black',
                      value: true,
                      onChanged: (_) {},
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final groupWidth = tester.getSize(find.byType(ExpressiveGroup)).width;
      expect(groupWidth, closeTo(320, 0.5));

      final tileFinders = find.descendant(
        of: find.byType(ExpressiveGroup),
        matching: find.byType(ExpressiveGroupTile),
      );
      expect(tileFinders, findsNWidgets(3));
      for (var i = 0; i < 3; i++) {
        final tileWidth = tester.getSize(tileFinders.at(i)).width;
        expect(tileWidth, closeTo(groupWidth, 0.5));
      }
    },
  );

  testWidgets(
    'ExpressiveConnectedButtons handles selection changes and allowReselect',
    (tester) async {
      var selected = 'auto';
      final events = <String>[];

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: StatefulBuilder(
              builder: (context, setState) => Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  ExpressiveConnectedButtons<String>(
                    selected: selected,
                    segments: const [
                      ExpressiveSegment(value: 'auto', label: 'Auto'),
                      ExpressiveSegment(value: 'adb', label: 'ADB'),
                      ExpressiveSegment(value: 'root', label: 'Root'),
                    ],
                    onChanged: (value) {
                      events.add(value);
                      setState(() => selected = value);
                    },
                  ),
                  const SizedBox(height: 12),
                  ExpressiveConnectedButtons<String>(
                    selected: selected,
                    allowReselect: true,
                    segments: const [
                      ExpressiveSegment(value: 'auto', label: 'ReselectAuto'),
                      ExpressiveSegment(value: 'root', label: 'ReselectRoot'),
                    ],
                    onChanged: (value) => events.add('re:$value'),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      // Tapping already selected segment when allowReselect=false does nothing
      await tester.tap(find.text('Auto'));
      await tester.pumpAndSettle();
      expect(events, isEmpty);

      // Switching to Root triggers onChanged
      await tester.tap(find.text('Root'));
      await tester.pumpAndSettle();
      expect(selected, 'root');
      expect(events, ['root']);

      // Tapping already selected segment when allowReselect=true fires callback
      await tester.tap(find.text('ReselectRoot'));
      await tester.pumpAndSettle();
      expect(events, ['root', 're:root']);
    },
  );

  testWidgets(
    'ExpressiveToggleButton toggles on tap, supports longPress, and computes cornerAt',
    (tester) async {
      var selected = false;
      var longPressed = 0;

      expect(
        ExpressiveToggleButton.cornerAt(selected: 0, pressed: 0),
        ExpressiveToggleButton.pillCorner,
      );
      expect(
        ExpressiveToggleButton.cornerAt(selected: 1, pressed: 0),
        ExpressiveToggleButton.squareCorner,
      );
      expect(
        ExpressiveToggleButton.cornerAt(selected: 1, pressed: 1),
        ExpressiveToggleButton.pressedCorner,
      );

      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: StatefulBuilder(
              builder: (context, setState) => Center(
                child: ExpressiveToggleButton(
                  selected: selected,
                  label: 'Wi-Fi',
                  onPressed: () => setState(() => selected = !selected),
                  onLongPress: () => longPressed++,
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.text('Wi-Fi'));
      await tester.pumpAndSettle();
      expect(selected, isTrue);

      await tester.longPress(find.text('Wi-Fi'));
      await tester.pumpAndSettle();
      expect(longPressed, 1);
    },
  );

  testWidgets(
    'StatStrip renders filled multi-metric strip and empty fallback',
    (tester) async {
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SizedBox(
              width: 360,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const StatStrip(metrics: []),
                  StatStrip(
                    fill: true,
                    metrics: [
                      StatMetric(
                        icon: Icons.south_rounded,
                        label: 'Down',
                        value: '12.4 MB/s',
                        template: '999.9 MB/s',
                      ),
                      StatMetric(
                        icon: Icons.north_rounded,
                        label: 'Up',
                        value: '3.1 MB/s',
                        template: '999.9 MB/s',
                      ),
                      StatMetric(
                        icon: Icons.devices_rounded,
                        label: 'Clients',
                        value: '4',
                        template: '99',
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text(ltrIsolate('12.4 MB/s')), findsOneWidget);
      expect(find.text(ltrIsolate('3.1 MB/s')), findsOneWidget);
      expect(find.text(ltrIsolate('4')), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('AccentEdgeCard renders child with colored edge strip', (
    tester,
  ) async {
    const edgeColor = Color(0xFF1F7A5C);
    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: Padding(
            padding: EdgeInsets.all(16),
            child: AccentEdgeCard(
              edgeColor: edgeColor,
              edgeWidth: 4,
              child: Text('Upstream Active'),
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Upstream Active'), findsOneWidget);
    final coloredBox = tester.widget<ColoredBox>(
      find.descendant(
        of: find.byType(AccentEdgeCard),
        matching: find.byType(ColoredBox),
      ),
    );
    expect(coloredBox.color, edgeColor);
    expect(tester.takeException(), isNull);
  });
}
