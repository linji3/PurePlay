# PurePlay Design System

## Primary System (Single Source of Truth)
- **Primary:** Google Material Design 3 (dark scheme, `Theme.Material3.Dark.NoActionBar`)
- **Touch floor:** Apple HIG `44dp` minimum hit target; primary CTA `48dp`
- **Do not mix** other breakpoint systems (no Ant Design / Carbon grids).

## Token Sources
| Category | File |
| :--- | :--- |
| Colors (semantic) | `app/src/main/res/values/colors.xml` |
| Spacing / radius / sizes | `app/src/main/res/values/dimens.xml` |
| Typography presets | `app/src/main/res/values/styles.xml` (`TextAppearance.PurePlay.*`) |
| Shapes | `app/src/main/res/drawable/bg_card.xml`, `bg_pill.xml`, `bg_tab_active.xml`, `bg_circle_btn.xml` |

## Rules
1. No raw hex colors in layouts/drawables; use semantic colors in `colors.xml`.
2. No magic dp/sp numbers; use `@dimen/...` tokens or `TextAppearance.PurePlay.*`.
3. Spacing on a `4dp / 8dp` rhythm: `0, 4, 8, 12, 16, 20, 24, 32, 40, 48, 64`.
4. Type scale: `12, 14, 15, 16, 20, 24` sp only.
5. Radius scale: `8, 12, 16, 999` dp (`bg_card` = 16, `bg_pill` = 999, buttons = 12/16).
6. Every clickable control is `>= 44dp`; primary CTA `>= 48dp`; clickable pills/rows need a ripple foreground.
7. List card spec: padding `12dp`, avatar `44dp`, inner gap `12dp`, bottom gap `12dp`, title `15sp` bold, meta `12sp`.

## Responsive (M3 Window Size Classes)
- `compact <600dp`: default `dimens.xml` — content max width `480dp`, screen padding `20dp`, audio padding `24dp`, disc `200dp`.
- `medium 600–839dp`: `values-sw600dp/dimens.xml` — content max width `720dp`, screen padding `32dp`, audio padding `64dp`, disc `280dp`.
- `expanded >=840dp`: `values-sw840dp/dimens.xml` — content max width `840dp`, screen padding `40dp`, audio padding `96dp`, disc `320dp`.
- Main list and playlist detail use a centered `ConstraintLayout` column with `layout_constraintWidth_max="@dimen/content_max_width"` so tablets don't stretch cards edge-to-edge.
