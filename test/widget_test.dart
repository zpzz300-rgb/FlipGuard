import 'package:flutter_test/flutter_test.dart';
import 'package:flip_cover_hub/main.dart';

void main() {
  testWidgets('App builds smoke test', (WidgetTester tester) async {
    await tester.pumpWidget(const FlipCoverHubApp());
    expect(find.byType(FlipCoverHubApp), findsOneWidget);
  });
}
