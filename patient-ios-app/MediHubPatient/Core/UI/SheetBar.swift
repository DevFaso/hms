import SwiftUI

// MARK: - The bar of a sheet

/// The title and the buttons at the top of a sheet, laid out by the app and
/// not by the system navigation bar.
///
/// On the lab result sheet the « Done » button sat on top of the first
/// section title: the list began under the bar's buttons instead of below
/// them. Every sheet had the same shape (a `NavigationStack`, an inline title,
/// toolbar buttons, a `List` or `Form` whose first row is a section header),
/// so every sheet uses this bar.
///
/// It is placed with `safeAreaInset`, which is what makes the overlap
/// impossible by construction: the scrolling content's safe area starts at the
/// bottom edge of this view, whatever height the title and the buttons take
/// (a large Dynamic Type size, a long French label). The system bar is hidden
/// on the sheet's root only; a screen pushed inside the sheet keeps its own
/// bar and its back button.
struct SheetBar<Leading: View, Trailing: View>: View {
    let title: String
    let leading: Leading
    let trailing: Trailing

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .center, spacing: 12) {
                leading
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .layoutPriority(1)
                Text(title)
                    .font(.headline)
                    .lineLimit(2)
                    .minimumScaleFactor(0.75)
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                    .layoutPriority(2)
                trailing
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .layoutPriority(1)
            }
            .padding(.horizontal, 16)
            .padding(.top, 14)
            .padding(.bottom, 10)
            .frame(minHeight: 56)
            Divider()
        }
        .background(Color(.systemGroupedBackground))
    }
}

extension View {
    /// A sheet's title with a button on each side.
    func sheetBar<Leading: View, Trailing: View>(
        _ title: String,
        @ViewBuilder leading: () -> Leading,
        @ViewBuilder trailing: () -> Trailing
    ) -> some View {
        safeAreaInset(edge: .top, spacing: 0) {
            SheetBar(title: title, leading: leading(), trailing: trailing())
        }
        .navigationTitle(title)
        .toolbar(.hidden, for: .navigationBar)
    }

    /// A sheet's title with a button on the leading side only (Done, Cancel, Close).
    func sheetBar<Leading: View>(_ title: String, @ViewBuilder leading: () -> Leading) -> some View {
        sheetBar(title, leading: leading, trailing: { EmptyView() })
    }
}
