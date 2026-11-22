package com.afwsamples.testdpc.policy.selfcontrol;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared modern card-and-banner UI toolkit matching {@link SelfControlDashboardFragment} so every
 * dialog, picker, and management screen shares one consistent Slate/Blue visual system.
 */
public final class SelfControlDialogUi {

  public static final int CARD_BG_WHITE = 0xFFFFFFFF;
  public static final int CARD_BG_SLATE = 0xFFF8FAFC;
  public static final int CARD_BORDER = 0xFFE2E8F0;
  public static final int CARD_BORDER_STRONG = 0xFFCBD5E1;

  public static final int CARD_SELECTED_BG = 0xFFEFF6FF;
  public static final int CARD_SELECTED_BORDER = 0xFF3B82F6;

  public static final int BANNER_INFO_BG = 0xFFEFF6FF;
  public static final int BANNER_INFO_BORDER = 0xFFBFDBFE;
  public static final int BANNER_INFO_TITLE = 0xFF1E3A8A;

  public static final int BANNER_WARN_BG = 0xFFFFFBEB;
  public static final int BANNER_WARN_BORDER = 0xFFFDE68A;
  public static final int BANNER_WARN_TITLE = 0xFF92400E;

  public static final int BANNER_DANGER_BG = 0xFFFEF2F2;
  public static final int BANNER_DANGER_BORDER = 0xFFFCA5A5;
  public static final int BANNER_DANGER_TITLE = 0xFF991B1B;

  public static final int BANNER_OK_BG = 0xFFECFDF5;
  public static final int BANNER_OK_BORDER = 0xFFA7F3D0;
  public static final int BANNER_OK_TITLE = 0xFF065F46;

  public static final int TEXT_PRIMARY = 0xFF0F172A;
  public static final int TEXT_SECONDARY = 0xFF475569;
  public static final int TEXT_MUTED = 0xFF64748B;
  public static final int ACCENT_BLUE = 0xFF2563EB;
  public static final int ACCENT_RED = 0xFFDC2626;

  private SelfControlDialogUi() {}

  public interface SwitchListener {
    void onToggle(Switch sw, boolean desiredState);
  }

  public interface IntCallback {
    void onSelected(int index);
  }

  public interface ChecklistCallback {
    void onSaved(boolean[] checkedStates);
  }

  public static final class ScrollContainer {
    public final ScrollView scrollView;
    public final LinearLayout body;

    ScrollContainer(ScrollView scrollView, LinearLayout body) {
      this.scrollView = scrollView;
      this.body = body;
    }
  }

  public static final class ActionItem {
    public final String title;
    public final String subtitle;
    public final boolean isDanger;
    public final Runnable onClick;

    public ActionItem(String title, String subtitle, boolean isDanger, Runnable onClick) {
      this.title = title;
      this.subtitle = subtitle;
      this.isDanger = isDanger;
      this.onClick = onClick;
    }

    public ActionItem(String title, String subtitle, Runnable onClick) {
      this(title, subtitle, false, onClick);
    }
  }

  public static final class ChecklistEntry {
    public final String title;
    public final String subtitle;
    public boolean checked;

    public ChecklistEntry(String title, String subtitle, boolean checked) {
      this.title = title;
      this.subtitle = subtitle;
      this.checked = checked;
    }
  }

  public static int dp(Context context, int dp) {
    float density = context.getResources().getDisplayMetrics().density;
    return Math.round(dp * density);
  }

  public static boolean isDarkTheme(Context context) {
    if (context == null) {
      return false;
    }
    android.content.res.TypedArray a =
        context.getTheme().obtainStyledAttributes(new int[] {android.R.attr.colorBackground});
    try {
      int bg = a.getColor(0, 0);
      if (Color.alpha(bg) > 0) {
        double lum = 0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg);
        return lum < 128.0;
      }
    } finally {
      a.recycle();
    }
    return false;
  }

  public static int textPrimary(Context context) {
    return isDarkTheme(context) ? 0xFFF1F5F9 : TEXT_PRIMARY;
  }

  public static int textSecondary(Context context) {
    return isDarkTheme(context) ? 0xFFCBD5E1 : TEXT_SECONDARY;
  }

  public static int textMuted(Context context) {
    return isDarkTheme(context) ? 0xFF94A3B8 : TEXT_MUTED;
  }

  private static int cardBgWhite(Context context) {
    return isDarkTheme(context) ? 0xFF1E293B : CARD_BG_WHITE;
  }

  private static int cardBgSlate(Context context) {
    return isDarkTheme(context) ? 0xFF1E293B : CARD_BG_SLATE;
  }

  private static int cardBorder(Context context) {
    return isDarkTheme(context) ? 0xFF334155 : CARD_BORDER;
  }

  private static int cardBorderStrong(Context context) {
    return isDarkTheme(context) ? 0xFF475569 : CARD_BORDER_STRONG;
  }

  private static int cardSelectedBg(Context context) {
    return isDarkTheme(context) ? 0xFF1E3A5F : CARD_SELECTED_BG;
  }

  private static int cardSelectedBorder(Context context) {
    return isDarkTheme(context) ? 0xFF60A5FA : CARD_SELECTED_BORDER;
  }

  private static int accentBlue(Context context) {
    return isDarkTheme(context) ? 0xFF60A5FA : ACCENT_BLUE;
  }

  private static int accentRed(Context context) {
    return isDarkTheme(context) ? 0xFFF87171 : ACCENT_RED;
  }

  public static Drawable makeCardDrawable(
      int fillColor, int strokeColor, int cornerDp, int strokeDp, Context context) {
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(fillColor);
    bg.setCornerRadius(dp(context, cornerDp));
    if (strokeDp > 0) {
      bg.setStroke(Math.max(1, dp(context, strokeDp)), strokeColor);
    }
    return bg;
  }

  public static Drawable makeInteractiveCardDrawable(
      Context context, int fillColor, int strokeColor, int cornerDp) {
    Drawable base = makeCardDrawable(fillColor, strokeColor, cornerDp, 1, context);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
      boolean isDangerFill = (fillColor == BANNER_DANGER_BG || fillColor == 0xFF450A0A);
      int ripple = isDangerFill ? 0x22DC2626 : (isDarkTheme(context) ? 0x2660A5FA : 0x182563EB);
      return new RippleDrawable(ColorStateList.valueOf(ripple), base, null);
    }
    return base;
  }

  public static ScrollContainer createScrollContainer(Context context) {
    ScrollView sv = new ScrollView(context);
    sv.setFillViewport(true);
    LinearLayout body = new LinearLayout(context);
    body.setOrientation(LinearLayout.VERTICAL);
    int h = dp(context, 16);
    int v = dp(context, 12);
    body.setPadding(h, v, h, dp(context, 8));
    sv.addView(body);
    return new ScrollContainer(sv, body);
  }

  public static LinearLayout createBannerCard(
      Context context,
      int fillColor,
      int borderColor,
      int titleColor,
      String title,
      String message) {
    boolean dark = isDarkTheme(context);
    int resolvedFill = fillColor;
    int resolvedBorder = borderColor;
    int resolvedTitle = titleColor;
    boolean isDanger = (titleColor == BANNER_DANGER_TITLE || fillColor == BANNER_DANGER_BG);
    if (dark) {
      if (fillColor == BANNER_INFO_BG) {
        resolvedFill = 0xFF172554;
        resolvedBorder = 0xFF1D4ED8;
        resolvedTitle = 0xFF93C5FD;
      } else if (fillColor == BANNER_WARN_BG) {
        resolvedFill = 0xFF451A03;
        resolvedBorder = 0xFFB45309;
        resolvedTitle = 0xFFFCD34D;
      } else if (fillColor == BANNER_DANGER_BG) {
        resolvedFill = 0xFF450A0A;
        resolvedBorder = 0xFFB91C1C;
        resolvedTitle = 0xFFFCA5A5;
      } else if (fillColor == BANNER_OK_BG) {
        resolvedFill = 0xFF064E3B;
        resolvedBorder = 0xFF059669;
        resolvedTitle = 0xFF6EE7B7;
      }
    }

    LinearLayout card = new LinearLayout(context);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackground(makeCardDrawable(resolvedFill, resolvedBorder, 12, 1, context));
    int p = dp(context, 13);
    card.setPadding(p, dp(context, 11), p, dp(context, 11));
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(context, 10);
    card.setLayoutParams(lp);

    if (!TextUtils.isEmpty(title)) {
      TextView titleTv = new TextView(context);
      titleTv.setText(title);
      titleTv.setTextSize(14f);
      titleTv.setTypeface(null, Typeface.BOLD);
      titleTv.setTextColor(resolvedTitle);
      card.addView(titleTv);
    }
    if (!TextUtils.isEmpty(message)) {
      TextView bodyTv = new TextView(context);
      bodyTv.setText(message);
      bodyTv.setTextSize(12.5f);
      bodyTv.setTextColor(
          dark ? (isDanger ? 0xFFFECACA : 0xFFE2E8F0) : (isDanger ? 0xFF7F1D1D : TEXT_SECONDARY));
      if (!TextUtils.isEmpty(title)) {
        bodyTv.setPadding(0, dp(context, 4), 0, 0);
      }
      card.addView(bodyTv);
    }
    return card;
  }

  public static LinearLayout createInfoBanner(Context context, String title, String message) {
    return createBannerCard(
        context, BANNER_INFO_BG, BANNER_INFO_BORDER, BANNER_INFO_TITLE, title, message);
  }

  public static LinearLayout createWarnBanner(Context context, String title, String message) {
    return createBannerCard(
        context, BANNER_WARN_BG, BANNER_WARN_BORDER, BANNER_WARN_TITLE, title, message);
  }

  public static LinearLayout createDangerBanner(Context context, String title, String message) {
    return createBannerCard(
        context, BANNER_DANGER_BG, BANNER_DANGER_BORDER, BANNER_DANGER_TITLE, title, message);
  }

  public static TextView createSectionLabel(Context context, String label) {
    TextView tv = new TextView(context);
    tv.setText(label);
    tv.setTextSize(12f);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setTextColor(textMuted(context));
    tv.setPadding(dp(context, 2), dp(context, 6), dp(context, 2), dp(context, 6));
    return tv;
  }

  public static LinearLayout createActionCard(
      Context context, String title, String subtitle, boolean isDanger, Runnable onClick) {
    boolean dark = isDarkTheme(context);
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    int fill = isDanger ? (dark ? 0xFF450A0A : BANNER_DANGER_BG) : cardBgSlate(context);
    int stroke = isDanger ? (dark ? 0xFFB91C1C : BANNER_DANGER_BORDER) : cardBorder(context);
    row.setBackground(makeInteractiveCardDrawable(context, fill, stroke, 12));
    int hp = dp(context, 14);
    int vp = dp(context, 11);
    row.setPadding(hp, vp, hp, vp);

    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(context, 8);
    row.setLayoutParams(lp);

    LinearLayout textCol = new LinearLayout(context);
    textCol.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams textLp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    textCol.setLayoutParams(textLp);

    TextView titleTv = new TextView(context);
    titleTv.setText(title);
    titleTv.setTextSize(14.5f);
    titleTv.setTypeface(null, Typeface.BOLD);
    titleTv.setTextColor(
        isDanger ? (dark ? 0xFFFCA5A5 : BANNER_DANGER_TITLE) : textPrimary(context));
    textCol.addView(titleTv);

    if (!TextUtils.isEmpty(subtitle)) {
      TextView subTv = new TextView(context);
      subTv.setText(subtitle);
      subTv.setTextSize(12f);
      subTv.setTextColor(isDanger ? (dark ? 0xFFFECACA : 0xFF7F1D1D) : textSecondary(context));
      subTv.setPadding(0, dp(context, 3), 0, 0);
      textCol.addView(subTv);
    }

    TextView chevron = new TextView(context);
    chevron.setText("›");
    chevron.setTextSize(20f);
    chevron.setTypeface(null, Typeface.BOLD);
    chevron.setTextColor(isDanger ? accentRed(context) : textMuted(context));
    chevron.setPadding(dp(context, 10), 0, 0, 0);

    row.addView(textCol);
    row.addView(chevron);

    if (onClick != null) {
      row.setClickable(true);
      row.setFocusable(true);
      row.setOnClickListener(v -> onClick.run());
    }
    return row;
  }

  public static LinearLayout createChoiceCard(
      Context context, String title, String subtitle, boolean selected, Runnable onClick) {
    boolean dark = isDarkTheme(context);
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    int fill = selected ? cardSelectedBg(context) : cardBgWhite(context);
    int stroke = selected ? cardSelectedBorder(context) : cardBorder(context);
    row.setBackground(makeInteractiveCardDrawable(context, fill, stroke, 12));
    int hp = dp(context, 14);
    int vp = dp(context, 11);
    row.setPadding(hp, vp, hp, vp);

    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(context, 8);
    row.setLayoutParams(lp);

    TextView badge = new TextView(context);
    badge.setText(selected ? "●" : "○");
    badge.setTextSize(16f);
    badge.setTypeface(null, Typeface.BOLD);
    badge.setTextColor(selected ? accentBlue(context) : textMuted(context));
    badge.setPadding(0, 0, dp(context, 12), 0);
    row.addView(badge);

    LinearLayout textCol = new LinearLayout(context);
    textCol.setOrientation(LinearLayout.VERTICAL);
    textCol.setLayoutParams(
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    TextView titleTv = new TextView(context);
    titleTv.setText(title);
    titleTv.setTextSize(14.5f);
    titleTv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    titleTv.setTextColor(
        selected ? (dark ? 0xFF93C5FD : BANNER_INFO_TITLE) : textPrimary(context));
    textCol.addView(titleTv);

    if (!TextUtils.isEmpty(subtitle)) {
      TextView subTv = new TextView(context);
      subTv.setText(subtitle);
      subTv.setTextSize(12f);
      subTv.setTextColor(textSecondary(context));
      subTv.setPadding(0, dp(context, 3), 0, 0);
      textCol.addView(subTv);
    }

    row.addView(textCol);

    if (onClick != null) {
      row.setClickable(true);
      row.setFocusable(true);
      row.setOnClickListener(v -> onClick.run());
    }
    return row;
  }

  public static LinearLayout createSwitchCard(
      Context context, String title, String subtitle, boolean checked, SwitchListener listener) {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBackground(
        makeInteractiveCardDrawable(context, cardBgSlate(context), cardBorder(context), 12));
    int hp = dp(context, 14);
    int vp = dp(context, 11);
    row.setPadding(hp, vp, hp, vp);

    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(context, 8);
    row.setLayoutParams(lp);

    LinearLayout textCol = new LinearLayout(context);
    textCol.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams textLp =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    textLp.rightMargin = dp(context, 12);
    textCol.setLayoutParams(textLp);

    TextView titleTv = new TextView(context);
    titleTv.setText(title);
    titleTv.setTextSize(14.5f);
    titleTv.setTypeface(null, Typeface.BOLD);
    titleTv.setTextColor(textPrimary(context));
    textCol.addView(titleTv);

    if (!TextUtils.isEmpty(subtitle)) {
      TextView subTv = new TextView(context);
      subTv.setText(subtitle);
      subTv.setTextSize(12f);
      subTv.setTextColor(textSecondary(context));
      subTv.setPadding(0, dp(context, 3), 0, 0);
      textCol.addView(subTv);
    }

    Switch sw = new Switch(context);
    sw.setTextOn("ON");
    sw.setTextOff("OFF");
    sw.setShowText(false);
    sw.setChecked(checked);
    sw.setFocusable(false);
    sw.setClickable(false);

    row.addView(textCol);
    row.addView(sw);

    row.setClickable(true);
    row.setFocusable(true);
    row.setOnClickListener(
        v -> {
          if (listener != null) {
            listener.onToggle(sw, !sw.isChecked());
          }
        });
    return row;
  }

  public static Button createStyledButton(
      Context context, String label, boolean primary, boolean isDanger, Runnable onClick) {
    boolean dark = isDarkTheme(context);
    Button btn = new Button(context);
    btn.setAllCaps(false);
    btn.setText(label);
    btn.setTextSize(14f);
    btn.setTypeface(null, Typeface.BOLD);
    int fill;
    int stroke;
    int textColor;
    if (primary && isDanger) {
      fill = ACCENT_RED;
      stroke = ACCENT_RED;
      textColor = Color.WHITE;
    } else if (primary) {
      fill = ACCENT_BLUE;
      stroke = ACCENT_BLUE;
      textColor = Color.WHITE;
    } else if (isDanger) {
      fill = dark ? 0xFF450A0A : BANNER_DANGER_BG;
      stroke = dark ? 0xFFB91C1C : BANNER_DANGER_BORDER;
      textColor = dark ? 0xFFFCA5A5 : BANNER_DANGER_TITLE;
    } else {
      fill = cardBgWhite(context);
      stroke = cardBorderStrong(context);
      textColor = textPrimary(context);
    }
    btn.setTextColor(textColor);
    btn.setBackground(makeInteractiveCardDrawable(context, fill, stroke, 10));
    int hp = dp(context, 14);
    int vp = dp(context, 10);
    btn.setPadding(hp, vp, hp, vp);
    btn.setMinHeight(dp(context, 42));
    if (onClick != null) {
      btn.setOnClickListener(v -> onClick.run());
    }
    return btn;
  }

  public static EditText createStyledInput(Context context, String hint, String initialText) {
    EditText input = new EditText(context);
    input.setHint(hint);
    if (initialText != null) {
      input.setText(initialText);
    }
    input.setTextSize(14f);
    input.setTextColor(textPrimary(context));
    input.setHintTextColor(textMuted(context));
    input.setBackground(
        makeCardDrawable(cardBgWhite(context), cardBorderStrong(context), 10, 1, context));
    int hp = dp(context, 12);
    int vp = dp(context, 10);
    input.setPadding(hp, vp, hp, vp);
    return input;
  }

  public static AlertDialog showActionMenuDialog(
      Context context,
      String title,
      String bannerTitle,
      String bannerBody,
      boolean isDangerBanner,
      List<ActionItem> items,
      String cancelText) {
    if (context == null || (context instanceof Activity && ((Activity) context).isFinishing())) {
      return null;
    }
    ScrollContainer sc = createScrollContainer(context);
    if (!TextUtils.isEmpty(bannerTitle) || !TextUtils.isEmpty(bannerBody)) {
      sc.body.addView(
          isDangerBanner
              ? createDangerBanner(context, bannerTitle, bannerBody)
              : createInfoBanner(context, bannerTitle, bannerBody));
    }
    final AlertDialog[] dlgRef = new AlertDialog[1];
    for (ActionItem item : items) {
      sc.body.addView(
          createActionCard(
              context,
              item.title,
              item.subtitle,
              item.isDanger,
              () -> {
                if (dlgRef[0] != null) {
                  dlgRef[0].dismiss();
                }
                if (item.onClick != null) {
                  item.onClick.run();
                }
              }));
    }
    AlertDialog.Builder builder =
        new AlertDialog.Builder(context)
            .setTitle(title)
            .setView(sc.scrollView)
            .setNegativeButton(
                !TextUtils.isEmpty(cancelText) ? cancelText : context.getString(android.R.string.cancel),
                null);
    dlgRef[0] = builder.create();
    dlgRef[0].show();
    return dlgRef[0];
  }

  public static AlertDialog showSingleChoiceDialog(
      Context context,
      String title,
      String introMessage,
      String[] titles,
      String[] subtitles,
      int selectedIndex,
      String neutralText,
      Runnable onNeutral,
      IntCallback onSelect) {
    if (context == null || (context instanceof Activity && ((Activity) context).isFinishing())) {
      return null;
    }
    ScrollContainer sc = createScrollContainer(context);
    if (!TextUtils.isEmpty(introMessage)) {
      sc.body.addView(createInfoBanner(context, null, introMessage));
    }
    final AlertDialog[] dlgRef = new AlertDialog[1];
    for (int i = 0; i < titles.length; i++) {
      final int idx = i;
      String sub = (subtitles != null && i < subtitles.length) ? subtitles[i] : null;
      sc.body.addView(
          createChoiceCard(
              context,
              titles[i],
              sub,
              i == selectedIndex,
              () -> {
                if (dlgRef[0] != null) {
                  dlgRef[0].dismiss();
                }
                if (onSelect != null) {
                  onSelect.onSelected(idx);
                }
              }));
    }
    AlertDialog.Builder builder =
        new AlertDialog.Builder(context)
            .setTitle(title)
            .setView(sc.scrollView)
            .setNegativeButton(android.R.string.cancel, null);
    if (!TextUtils.isEmpty(neutralText) && onNeutral != null) {
      builder.setNeutralButton(neutralText, (d, w) -> onNeutral.run());
    }
    dlgRef[0] = builder.create();
    dlgRef[0].show();
    return dlgRef[0];
  }

  /**
   * Renders a modern, optionally searchable checklist dialog backed by a recycled {@link ListView}
   * so large lists (installed apps, presets, Special Access, Settings sections) scroll smoothly.
   */
  public static AlertDialog showChecklistDialog(
      Context context,
      String title,
      String introMessage,
      boolean forceSearch,
      List<ChecklistEntry> entries,
      String positiveText,
      String neutralText,
      Runnable onNeutral,
      ChecklistCallback onSave) {
    if (context == null || (context instanceof Activity && ((Activity) context).isFinishing())) {
      return null;
    }
    LinearLayout root = new LinearLayout(context);
    root.setOrientation(LinearLayout.VERTICAL);
    int hp = dp(context, 16);
    root.setPadding(hp, dp(context, 10), hp, dp(context, 4));

    if (!TextUtils.isEmpty(introMessage)) {
      root.addView(createInfoBanner(context, null, introMessage));
    }

    TextView countTv = new TextView(context);
    countTv.setTextSize(12.5f);
    countTv.setTypeface(null, Typeface.BOLD);
    countTv.setTextColor(textMuted(context));
    countTv.setPadding(dp(context, 2), 0, dp(context, 2), dp(context, 6));
    Runnable updateCount =
        () -> {
          int count = 0;
          for (ChecklistEntry e : entries) {
            if (e.checked) count++;
          }
          countTv.setText(count + " of " + entries.size() + " selected");
        };
    updateCount.run();
    root.addView(countTv);

    boolean showSearch = forceSearch || entries.size() > 8;
    final List<ChecklistEntry> visible = new ArrayList<>(entries);

    EditText searchBox = null;
    if (showSearch) {
      searchBox = createStyledInput(context, "Search items…", "");
      LinearLayout.LayoutParams slp =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      slp.bottomMargin = dp(context, 8);
      searchBox.setLayoutParams(slp);
      root.addView(searchBox);
    }

    ListView lv = new ListView(context);
    lv.setDivider(new ColorDrawable(Color.TRANSPARENT));
    lv.setDividerHeight(dp(context, 6));
    lv.setVerticalScrollBarEnabled(true);
    int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
    int maxChecklistHeight =
        Math.min(dp(context, 420), Math.max(dp(context, 160), (int) (screenHeight * 0.45f)));
    int listHeight =
        Math.min(maxChecklistHeight, Math.max(dp(context, 140), entries.size() * dp(context, 68)));
    LinearLayout.LayoutParams llp =
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight);
    lv.setLayoutParams(llp);

    final boolean dark = isDarkTheme(context);
    ArrayAdapter<ChecklistEntry> adapter =
        new ArrayAdapter<ChecklistEntry>(context, 0, visible) {
          @Override
          public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout card;
            CheckBox cb;
            TextView tTv;
            TextView sTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof ViewHolder) {
              card = (LinearLayout) convertView;
              ViewHolder vh = (ViewHolder) card.getTag();
              cb = vh.cb;
              tTv = vh.titleTv;
              sTv = vh.subTv;
            } else {
              card = new LinearLayout(context);
              card.setOrientation(LinearLayout.HORIZONTAL);
              card.setGravity(Gravity.CENTER_VERTICAL);
              int ch = dp(context, 12);
              int cv = dp(context, 10);
              card.setPadding(ch, cv, ch, cv);

              cb = new CheckBox(context);
              cb.setFocusable(false);
              cb.setClickable(false);
              card.addView(cb);

              LinearLayout col = new LinearLayout(context);
              col.setOrientation(LinearLayout.VERTICAL);
              LinearLayout.LayoutParams colLp =
                  new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
              colLp.leftMargin = dp(context, 8);
              col.setLayoutParams(colLp);

              tTv = new TextView(context);
              tTv.setTextSize(14f);
              tTv.setTypeface(null, Typeface.BOLD);
              col.addView(tTv);

              sTv = new TextView(context);
              sTv.setTextSize(12f);
              sTv.setTextColor(textSecondary(context));
              sTv.setPadding(0, dp(context, 2), 0, 0);
              col.addView(sTv);

              card.addView(col);
              card.setTag(new ViewHolder(cb, tTv, sTv));
            }
            ChecklistEntry entry = getItem(position);
            if (entry != null) {
              cb.setChecked(entry.checked);
              tTv.setText(entry.title);
              tTv.setTextColor(
                  entry.checked
                      ? (dark ? 0xFF93C5FD : BANNER_INFO_TITLE)
                      : textPrimary(context));
              if (TextUtils.isEmpty(entry.subtitle)) {
                sTv.setVisibility(View.GONE);
              } else {
                sTv.setVisibility(View.VISIBLE);
                sTv.setText(entry.subtitle);
                sTv.setTextColor(textSecondary(context));
              }
              card.setBackground(
                  makeInteractiveCardDrawable(
                      context,
                      entry.checked ? cardSelectedBg(context) : cardBgWhite(context),
                      entry.checked ? cardSelectedBorder(context) : cardBorder(context),
                      10));
            }
            return card;
          }
        };
    lv.setAdapter(adapter);
    lv.setOnItemClickListener(
        (parent, view, position, id) -> {
          ChecklistEntry item = visible.get(position);
          item.checked = !item.checked;
          adapter.notifyDataSetChanged();
          updateCount.run();
        });
    root.addView(lv);

    if (searchBox != null) {
      searchBox.addTextChangedListener(
          new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
              String q = s.toString().trim().toLowerCase(Locale.ROOT);
              visible.clear();
              for (ChecklistEntry e : entries) {
                if (q.isEmpty()
                    || (e.title != null && e.title.toLowerCase(Locale.ROOT).contains(q))
                    || (e.subtitle != null && e.subtitle.toLowerCase(Locale.ROOT).contains(q))) {
                  visible.add(e);
                }
              }
              adapter.notifyDataSetChanged();
            }
          });
    }

    AlertDialog.Builder builder =
        new AlertDialog.Builder(context)
            .setTitle(title)
            .setView(root)
            .setPositiveButton(
                !TextUtils.isEmpty(positiveText) ? positiveText : context.getString(android.R.string.ok),
                (d, w) -> {
                  if (onSave != null) {
                    boolean[] result = new boolean[entries.size()];
                    for (int i = 0; i < entries.size(); i++) {
                      result[i] = entries.get(i).checked;
                    }
                    onSave.onSaved(result);
                  }
                })
            .setNegativeButton(android.R.string.cancel, null);
    if (!TextUtils.isEmpty(neutralText) && onNeutral != null) {
      builder.setNeutralButton(neutralText, (d, w) -> onNeutral.run());
    }
    AlertDialog dialog = builder.create();
    dialog.show();
    return dialog;
  }

  /**
   * Renders a searchable scrollable card list for clicking a single row (e.g. App Scan Tiers,
   * Pending Changes, Custom Rules).
   */
  public static AlertDialog showSearchableActionListDialog(
      Context context,
      String title,
      String introMessage,
      boolean forceSearch,
      List<ActionItem> items,
      String positiveText,
      String neutralText,
      Runnable onNeutral) {
    if (context == null || (context instanceof Activity && ((Activity) context).isFinishing())) {
      return null;
    }
    LinearLayout root = new LinearLayout(context);
    root.setOrientation(LinearLayout.VERTICAL);
    int hp = dp(context, 16);
    root.setPadding(hp, dp(context, 10), hp, dp(context, 4));

    if (!TextUtils.isEmpty(introMessage)) {
      root.addView(createInfoBanner(context, null, introMessage));
    }

    boolean showSearch = forceSearch || items.size() > 8;
    final List<ActionItem> visible = new ArrayList<>(items);

    EditText searchBox = null;
    if (showSearch) {
      searchBox = createStyledInput(context, "Search…", "");
      LinearLayout.LayoutParams slp =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      slp.bottomMargin = dp(context, 8);
      searchBox.setLayoutParams(slp);
      root.addView(searchBox);
    }

    ListView lv = new ListView(context);
    lv.setDivider(new ColorDrawable(Color.TRANSPARENT));
    lv.setDividerHeight(dp(context, 6));
    int screenHeight = context.getResources().getDisplayMetrics().heightPixels;
    int maxActionListHeight =
        Math.min(dp(context, 430), Math.max(dp(context, 160), (int) (screenHeight * 0.48f)));
    int listHeight =
        Math.min(maxActionListHeight, Math.max(dp(context, 140), items.size() * dp(context, 72)));
    lv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

    final boolean dark = isDarkTheme(context);
    final AlertDialog[] dlgRef = new AlertDialog[1];
    ArrayAdapter<ActionItem> adapter =
        new ArrayAdapter<ActionItem>(context, 0, visible) {
          @Override
          public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout card;
            TextView tTv;
            TextView sTv;
            TextView chv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof ActionHolder) {
              card = (LinearLayout) convertView;
              ActionHolder ah = (ActionHolder) card.getTag();
              tTv = ah.titleTv;
              sTv = ah.subTv;
              chv = ah.chevron;
            } else {
              card = new LinearLayout(context);
              card.setOrientation(LinearLayout.HORIZONTAL);
              card.setGravity(Gravity.CENTER_VERTICAL);
              int ch = dp(context, 14);
              int cv = dp(context, 10);
              card.setPadding(ch, cv, ch, cv);

              LinearLayout col = new LinearLayout(context);
              col.setOrientation(LinearLayout.VERTICAL);
              col.setLayoutParams(
                  new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

              tTv = new TextView(context);
              tTv.setTextSize(14.5f);
              tTv.setTypeface(null, Typeface.BOLD);
              col.addView(tTv);

              sTv = new TextView(context);
              sTv.setTextSize(12f);
              sTv.setPadding(0, dp(context, 2), 0, 0);
              col.addView(sTv);

              chv = new TextView(context);
              chv.setText("›");
              chv.setTextSize(20f);
              chv.setTypeface(null, Typeface.BOLD);
              chv.setPadding(dp(context, 10), 0, 0, 0);

              card.addView(col);
              card.addView(chv);
              card.setTag(new ActionHolder(tTv, sTv, chv));
            }
            ActionItem item = getItem(position);
            if (item != null) {
              tTv.setText(item.title);
              tTv.setTextColor(
                  item.isDanger
                      ? (dark ? 0xFFFCA5A5 : BANNER_DANGER_TITLE)
                      : textPrimary(context));
              if (TextUtils.isEmpty(item.subtitle)) {
                sTv.setVisibility(View.GONE);
              } else {
                sTv.setVisibility(View.VISIBLE);
                sTv.setText(item.subtitle);
                sTv.setTextColor(
                    item.isDanger ? (dark ? 0xFFFECACA : 0xFF7F1D1D) : textSecondary(context));
              }
              chv.setTextColor(item.isDanger ? accentRed(context) : textMuted(context));
              card.setBackground(
                  makeInteractiveCardDrawable(
                      context,
                      item.isDanger
                          ? (dark ? 0xFF450A0A : BANNER_DANGER_BG)
                          : cardBgSlate(context),
                      item.isDanger
                          ? (dark ? 0xFFB91C1C : BANNER_DANGER_BORDER)
                          : cardBorder(context),
                      12));
            }
            return card;
          }
        };
    lv.setAdapter(adapter);
    lv.setOnItemClickListener(
        (parent, view, position, id) -> {
          ActionItem picked = visible.get(position);
          if (dlgRef[0] != null) {
            dlgRef[0].dismiss();
          }
          if (picked.onClick != null) {
            picked.onClick.run();
          }
        });
    root.addView(lv);

    if (searchBox != null) {
      searchBox.addTextChangedListener(
          new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
              String q = s.toString().trim().toLowerCase(Locale.ROOT);
              visible.clear();
              for (ActionItem item : items) {
                if (q.isEmpty()
                    || (item.title != null && item.title.toLowerCase(Locale.ROOT).contains(q))
                    || (item.subtitle != null
                        && item.subtitle.toLowerCase(Locale.ROOT).contains(q))) {
                  visible.add(item);
                }
              }
              adapter.notifyDataSetChanged();
            }
          });
    }

    AlertDialog.Builder builder = new AlertDialog.Builder(context).setTitle(title).setView(root);
    if (!TextUtils.isEmpty(positiveText)) {
      builder.setPositiveButton(positiveText, null);
    } else {
      builder.setNegativeButton(android.R.string.cancel, null);
    }
    if (!TextUtils.isEmpty(neutralText) && onNeutral != null) {
      builder.setNeutralButton(neutralText, (d, w) -> onNeutral.run());
    }
    dlgRef[0] = builder.create();
    dlgRef[0].show();
    return dlgRef[0];
  }

  private static final class ViewHolder {
    final CheckBox cb;
    final TextView titleTv;
    final TextView subTv;

    ViewHolder(CheckBox cb, TextView titleTv, TextView subTv) {
      this.cb = cb;
      this.titleTv = titleTv;
      this.subTv = subTv;
    }
  }

  private static final class ActionHolder {
    final TextView titleTv;
    final TextView subTv;
    final TextView chevron;

    ActionHolder(TextView titleTv, TextView subTv, TextView chevron) {
      this.titleTv = titleTv;
      this.subTv = subTv;
      this.chevron = chevron;
    }
  }
}
