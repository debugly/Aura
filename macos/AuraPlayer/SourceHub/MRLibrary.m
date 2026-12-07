#import "MRLibrary.h"
#import "MRLibraryButton.h"
#import "MRTVBoxSourceManager.h"
#import "MREpisodeDownload.h"

NSString *const MRHistory = @"播放历史";
NSString *const MRFavorites = @"我的收藏";
NSString *const MRLibraryChanged = @"MRLibraryChanged";

@implementation MRLibrary

+ (NSDictionary *)recordForVod:(MRTVBoxVodItem *)vod site:(MRTVBoxSite *)site
{
    return @{@"id": @[site.api ?: @"", site.key ?: @"", vod.vodId ?: @""],
             @"title": vod.vodName ?: @"",
             @"site": site.name ?: @"",
             @"type": @(site.type),
             @"logo": vod.vodPic ?: @"",
             @"subtitle": vod.vodRemarks ?: @""};
}

+ (NSArray *)records:(NSString *)section
{
    NSString *key = [@"Aura.Library." stringByAppendingString:section];
    return [[NSUserDefaults standardUserDefaults] arrayForKey:key] ?: @[];
}

+ (BOOL)contains:(NSArray *)identity section:(NSString *)section
{
    return [[[self records:section] valueForKey:@"id"] containsObject:identity];
}

+ (void)update:(NSArray *)identity record:(NSDictionary *)record section:(NSString *)section moveToTop:(BOOL)moveToTop
{
    if (!identity || !section.length) return;
    NSMutableArray *rows = [[self records:section] mutableCopy];
    NSUInteger index = [[rows valueForKey:@"id"] indexOfObject:identity];
    if (record) {
        NSDictionary *snapshot = [record copy];
        if (index != NSNotFound) {
            if (moveToTop) {
                [rows removeObjectAtIndex:index];
                [rows insertObject:snapshot atIndex:0];
            } else {
                rows[index] = snapshot;
            }
        } else {
            [rows insertObject:snapshot atIndex:0];
        }
    } else if (index != NSNotFound) {
        [rows removeObjectAtIndex:index];
    }
    if ([section isEqual:MRHistory] && rows.count > 200) [rows removeLastObject];
    [[NSUserDefaults standardUserDefaults] setObject:rows forKey:[@"Aura.Library." stringByAppendingString:section]];
    [[NSNotificationCenter defaultCenter] postNotificationName:MRLibraryChanged object:section];
}

+ (void)save:(NSDictionary *)record section:(NSString *)section
{
    [self update:record[@"id"] record:record section:section moveToTop:YES];
}

+ (void)updateInPlace:(NSDictionary *)record section:(NSString *)section
{
    [self update:record[@"id"] record:record section:section moveToTop:NO];
}

+ (void)remove:(NSArray *)identity section:(NSString *)section
{
    [self update:identity record:nil section:section moveToTop:NO];
}

@end

// ==================== Dedicated Download Row Cell (Live Progress + Pause/Continue/Retry/Play) ====================

@interface MRDownloadRowView : NSView
@property (nonatomic, copy) NSArray *recordId;
@property (nonatomic, strong) NSDictionary *record;
@property (nonatomic, strong) NSImageView *poster;
@property (nonatomic, strong) NSTextField *titleLabel;
@property (nonatomic, strong) NSTextField *subtitleLabel;
@property (nonatomic, strong) NSView *progressTrack;
@property (nonatomic, strong) NSView *progressFill;
@property (nonatomic, strong) NSLayoutConstraint *progressWidthConstraint;
@property (nonatomic, strong) MRLibraryButton *actionButton;
@property (nonatomic, strong) MRLibraryButton *deleteButton;
@property (nonatomic, copy) void (^onPrimaryAction)(NSDictionary *record);
@property (nonatomic, copy) void (^onDeleteAction)(NSDictionary *record);
- (void)applyRecord:(NSDictionary *)record;
@end

@implementation MRDownloadRowView

- (instancetype)initWithFrame:(NSRect)frameRect
{
    self = [super initWithFrame:frameRect];
    if (self) {
        self.poster = [[NSImageView alloc] init];
        self.poster.wantsLayer = YES;
        self.poster.layer.masksToBounds = YES;
        self.poster.layer.cornerRadius = 5;
        self.poster.layer.backgroundColor = [NSColor colorWithWhite:1 alpha:0.08].CGColor;
        self.poster.imageScaling = NSImageScaleAxesIndependently;

        self.titleLabel = [NSTextField labelWithString:@""];
        self.titleLabel.font = [NSFont systemFontOfSize:13.5 weight:NSFontWeightSemibold];
        self.titleLabel.textColor = NSColor.labelColor;
        self.titleLabel.lineBreakMode = NSLineBreakByTruncatingTail;

        self.subtitleLabel = [NSTextField labelWithString:@""];
        self.subtitleLabel.font = [NSFont systemFontOfSize:11.5 weight:NSFontWeightMedium];
        self.subtitleLabel.lineBreakMode = NSLineBreakByTruncatingTail;

        self.progressTrack = [[NSView alloc] init];
        self.progressTrack.wantsLayer = YES;
        self.progressTrack.layer.cornerRadius = 2;
        self.progressTrack.layer.backgroundColor = [NSColor colorWithWhite:1 alpha:0.12].CGColor;

        self.progressFill = [[NSView alloc] init];
        self.progressFill.wantsLayer = YES;
        self.progressFill.layer.cornerRadius = 2;
        self.progressFill.translatesAutoresizingMaskIntoConstraints = NO;
        [self.progressTrack addSubview:self.progressFill];

        self.actionButton = [MRLibraryButton buttonWithTitle:@"" symbol:@"play.fill" target:self action:@selector(primaryClicked)];
        self.deleteButton = [MRLibraryButton buttonWithTitle:@"" symbol:@"trash" target:self action:@selector(deleteClicked)];
        self.deleteButton.toolTip = @"删除下载";

        for (NSView *v in @[self.poster, self.titleLabel, self.subtitleLabel, self.progressTrack, self.actionButton, self.deleteButton]) {
            v.translatesAutoresizingMaskIntoConstraints = NO;
            [self addSubview:v];
        }

        self.progressWidthConstraint = [self.progressFill.widthAnchor constraintEqualToAnchor:self.progressTrack.widthAnchor multiplier:0.02];

        [NSLayoutConstraint activateConstraints:@[
            [self.poster.leadingAnchor constraintEqualToAnchor:self.leadingAnchor constant:6],
            [self.poster.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.poster.widthAnchor constraintEqualToConstant:38],
            [self.poster.heightAnchor constraintEqualToConstant:54],

            [self.deleteButton.trailingAnchor constraintEqualToAnchor:self.trailingAnchor constant:-6],
            [self.deleteButton.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.deleteButton.widthAnchor constraintEqualToConstant:28],
            [self.deleteButton.heightAnchor constraintEqualToConstant:28],

            [self.actionButton.trailingAnchor constraintEqualToAnchor:self.deleteButton.leadingAnchor constant:-6],
            [self.actionButton.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.actionButton.widthAnchor constraintEqualToConstant:28],
            [self.actionButton.heightAnchor constraintEqualToConstant:28],

            [self.titleLabel.leadingAnchor constraintEqualToAnchor:self.poster.trailingAnchor constant:12],
            [self.titleLabel.trailingAnchor constraintEqualToAnchor:self.actionButton.leadingAnchor constant:-10],
            [self.titleLabel.topAnchor constraintEqualToAnchor:self.poster.topAnchor constant:2],

            [self.subtitleLabel.leadingAnchor constraintEqualToAnchor:self.titleLabel.leadingAnchor],
            [self.subtitleLabel.trailingAnchor constraintEqualToAnchor:self.titleLabel.trailingAnchor],
            [self.subtitleLabel.topAnchor constraintEqualToAnchor:self.titleLabel.bottomAnchor constant:4],

            [self.progressTrack.leadingAnchor constraintEqualToAnchor:self.titleLabel.leadingAnchor],
            [self.progressTrack.trailingAnchor constraintEqualToAnchor:self.titleLabel.trailingAnchor],
            [self.progressTrack.topAnchor constraintEqualToAnchor:self.subtitleLabel.bottomAnchor constant:7],
            [self.progressTrack.heightAnchor constraintEqualToConstant:4],

            [self.progressFill.leadingAnchor constraintEqualToAnchor:self.progressTrack.leadingAnchor],
            [self.progressFill.topAnchor constraintEqualToAnchor:self.progressTrack.topAnchor],
            [self.progressFill.bottomAnchor constraintEqualToAnchor:self.progressTrack.bottomAnchor],
            self.progressWidthConstraint,
        ]];
    }
    return self;
}

- (void)viewDidChangeEffectiveAppearance
{
    [super viewDidChangeEffectiveAppearance];
    if (self.record) {
        [self applyRecord:self.record];
    }
}

- (void)applyRecord:(NSDictionary *)record
{
    self.record = record;
    self.recordId = record[@"id"];

    NSString *title = record[@"title"] ?: @"离线剧集";
    self.titleLabel.stringValue = title;

    MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:record];
    double progress = [MREpisodeDownload progressForRecord:record];
    NSString *statusText = [MREpisodeDownload statusTextForRecord:record];
    NSString *site = record[@"site"] ?: @"";
    self.subtitleLabel.stringValue = site.length ? [NSString stringWithFormat:@"%@  ·  %@", site, statusText] : statusText;

    NSColor *emerald = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];
    NSColor *amber = [NSColor colorWithRed:1.00 green:0.65 blue:0.15 alpha:1.0];
    NSColor *crimson = [NSColor colorWithRed:1.00 green:0.32 blue:0.28 alpha:1.0];

    BOOL isRetrying = (state == MREpisodeDownloadStateDownloading && [statusText containsString:@"自动重试"]);

    if (state == MREpisodeDownloadStateCompleted) {
        self.subtitleLabel.textColor = emerald;
        self.progressTrack.hidden = YES;
        [self.actionButton setSymbol:@"play.fill"];
        self.actionButton.emphasized = NO;
        self.actionButton.accentColor = emerald;
        self.actionButton.toolTip = @"本地播放";
    } else {
        self.progressTrack.hidden = NO;
        double clamped = MAX(0.02, MIN(1.0, progress));
        [self updateProgressFraction:clamped];

        if (state == MREpisodeDownloadStateQueued || state == MREpisodeDownloadStateDownloading) {
            NSColor *activeColor = isRetrying ? amber : [NSColor controlAccentColor];
            self.subtitleLabel.textColor = activeColor;
            dispatch_block_t applyProgressColor = ^{
                self.progressFill.layer.backgroundColor = activeColor.CGColor;
            };
            if (@available(macOS 11.0, *)) {
                [self.effectiveAppearance performAsCurrentDrawingAppearance:applyProgressColor];
            } else {
                applyProgressColor();
            }
            [self.actionButton setSymbol:@"pause.fill"];
            self.actionButton.accentColor = isRetrying ? amber : nil;
            self.actionButton.emphasized = !isRetrying;
            self.actionButton.toolTip = @"暂停下载";
        } else if (state == MREpisodeDownloadStatePaused) {
            self.subtitleLabel.textColor = amber;
            self.progressFill.layer.backgroundColor = amber.CGColor;
            [self.actionButton setSymbol:@"play.fill"];
            self.actionButton.emphasized = NO;
            self.actionButton.accentColor = amber;
            self.actionButton.toolTip = @"继续下载";
        } else {
            self.subtitleLabel.textColor = crimson;
            self.progressFill.layer.backgroundColor = crimson.CGColor;
            [self.actionButton setSymbol:@"arrow.clockwise"];
            self.actionButton.emphasized = NO;
            self.actionButton.accentColor = crimson;
            self.actionButton.toolTip = @"重试下载";
        }
    }
}

- (void)updateProgressFraction:(double)fraction
{
    self.progressWidthConstraint.active = NO;
    self.progressWidthConstraint = [self.progressFill.widthAnchor constraintEqualToAnchor:self.progressTrack.widthAnchor
                                                                             multiplier:(CGFloat)fraction];
    self.progressWidthConstraint.active = YES;
}

- (void)primaryClicked
{
    if (self.onPrimaryAction && self.record) {
        self.onPrimaryAction(self.record);
    }
}

- (void)deleteClicked
{
    if (self.onDeleteAction && self.record) {
        self.onDeleteAction(self.record);
    }
}

@end

// ==================== MRLibraryController ====================

@interface MRLibraryController () <NSTableViewDataSource, NSTableViewDelegate>
@property (nonatomic, copy) NSString *section;
@property (nonatomic, copy) NSArray<MRLibraryButton *> *sectionButtons;
@property (nonatomic, strong) NSTextField *heading;
@property (nonatomic, strong) NSTableView *table;
@property (nonatomic, strong) NSTextField *emptyLabel;
@property (nonatomic, strong) MRLibraryButton *openButton;
@property (nonatomic, strong) MRLibraryButton *removeButton;
@property (nonatomic, copy) NSArray *rows;
@end

@implementation MRLibraryController

- (void)dealloc
{
    [[NSNotificationCenter defaultCenter] removeObserver:self];
}

- (void)viewWillAppear
{
    [super viewWillAppear];
    NSWindow *window = self.view.window;
    if (window) {
        window.opaque = NO;
        window.backgroundColor = [NSColor clearColor];
    }
}

- (void)loadView
{
    NSVisualEffectView *bg = [[NSVisualEffectView alloc] initWithFrame:NSMakeRect(0, 0, 720, 400)];
    bg.material = NSVisualEffectMaterialHUDWindow;
    bg.blendingMode = NSVisualEffectBlendingModeBehindWindow;
    bg.state = NSVisualEffectStateActive;
    bg.appearance = [NSAppearance appearanceNamed:NSAppearanceNameDarkAqua];
    self.view = bg;

    NSView *rail = [[NSView alloc] init];
    rail.wantsLayer = YES;
    rail.layer.backgroundColor = [NSColor colorWithWhite:1.0 alpha:0.045].CGColor;
    NSView *railDivider = [[NSView alloc] init];
    railDivider.wantsLayer = YES;
    railDivider.layer.backgroundColor = [NSColor colorWithWhite:1.0 alpha:0.10].CGColor;
    NSTextField *libraryTitle = [NSTextField labelWithString:@"个人中心"];
    libraryTitle.font = [NSFont systemFontOfSize:16 weight:NSFontWeightBold];
    NSStackView *navigation = [[NSStackView alloc] init];
    navigation.alignment = NSLayoutAttributeLeading;
    navigation.orientation = NSUserInterfaceLayoutOrientationVertical;
    navigation.spacing = 8;
    NSMutableArray *buttons = [NSMutableArray array];
    for (NSArray *item in @[@[MRFavorites, @"bookmark"], @[MRHistory, @"clock"], @[MRDownloads, @"arrow.down.circle"]]) {
        MRLibraryButton *button = [MRLibraryButton buttonWithTitle:item[0] symbol:item[1] target:self action:@selector(selectSection:)];
        [button.widthAnchor constraintEqualToConstant:120].active = YES;
        [button.heightAnchor constraintEqualToConstant:32].active = YES;
        [navigation addArrangedSubview:button];
        [buttons addObject:button];
    }
    self.sectionButtons = buttons;
    self.section = MRFavorites;
    self.heading = [NSTextField labelWithString:self.section];
    self.heading.font = [NSFont systemFontOfSize:19 weight:NSFontWeightSemibold];
    NSButton *done = [NSButton buttonWithTitle:@"✕" target:self action:@selector(close)];
    done.focusRingType = NSFocusRingTypeNone;
    done.bordered = NO;
    done.wantsLayer = YES;
    done.layer.cornerRadius = 13.0;
    done.layer.backgroundColor = [NSColor colorWithWhite:1.0 alpha:0.08].CGColor;
    done.layer.borderWidth = 1.0;
    done.layer.borderColor = [NSColor colorWithWhite:1.0 alpha:0.12].CGColor;
    done.font = [NSFont systemFontOfSize:12 weight:NSFontWeightSemibold];
    done.contentTintColor = [NSColor colorWithWhite:1.0 alpha:0.90];
    done.toolTip = @"关闭个人中心 (Esc)";
    done.accessibilityLabel = @"关闭个人中心";
    done.keyEquivalent = @"\e";
    self.table = [[NSTableView alloc] init];
    self.table.focusRingType = NSFocusRingTypeNone;
    self.table.headerView = nil;
    self.table.backgroundColor = NSColor.clearColor;
    self.table.rowHeight = 68;
    self.table.style = NSTableViewStyleFullWidth;
    self.table.intercellSpacing = NSMakeSize(0, 4);
    NSTableColumn *col = [[NSTableColumn alloc] initWithIdentifier:@"record"];
    col.resizingMask = NSTableColumnAutoresizingMask;
    [self.table addTableColumn:col];
    self.table.delegate = self;
    self.table.dataSource = self;
    self.table.target = self;
    self.table.doubleAction = @selector(open);
    NSScrollView *scroll = [[NSScrollView alloc] init];
    scroll.borderType = NSNoBorder;
    scroll.focusRingType = NSFocusRingTypeNone;
    scroll.hasVerticalScroller = YES;
    scroll.drawsBackground = NO;
    scroll.documentView = self.table;
    self.emptyLabel = [NSTextField labelWithString:@""];
    self.emptyLabel.textColor = NSColor.secondaryLabelColor;
    self.openButton = [MRLibraryButton buttonWithTitle:@"打开" symbol:@"arrow.up.forward" target:self action:@selector(open)];
    self.removeButton = [MRLibraryButton buttonWithTitle:@"移除" symbol:@"trash" target:self action:@selector(remove)];
    for (NSView *v in @[rail, railDivider, libraryTitle, navigation, self.heading, done, scroll, self.emptyLabel, self.openButton, self.removeButton]) {
        v.translatesAutoresizingMaskIntoConstraints = NO;
        [self.view addSubview:v];
    }
    [NSLayoutConstraint activateConstraints:@[
        [rail.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
        [rail.topAnchor constraintEqualToAnchor:self.view.topAnchor],
        [rail.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor],
        [rail.widthAnchor constraintEqualToConstant:152],
        [railDivider.leadingAnchor constraintEqualToAnchor:rail.trailingAnchor],
        [railDivider.topAnchor constraintEqualToAnchor:self.view.topAnchor],
        [railDivider.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor],
        [railDivider.widthAnchor constraintEqualToConstant:1],
        [libraryTitle.leadingAnchor constraintEqualToAnchor:rail.leadingAnchor constant:18],
        [libraryTitle.topAnchor constraintEqualToAnchor:rail.topAnchor constant:22],
        [navigation.leadingAnchor constraintEqualToAnchor:rail.leadingAnchor constant:16],
        [navigation.topAnchor constraintEqualToAnchor:libraryTitle.bottomAnchor constant:21],
        [self.heading.leadingAnchor constraintEqualToAnchor:rail.trailingAnchor constant:22],
        [self.heading.centerYAnchor constraintEqualToAnchor:libraryTitle.centerYAnchor],
        [done.centerYAnchor constraintEqualToAnchor:self.heading.centerYAnchor],
        [done.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-18],
        [done.widthAnchor constraintEqualToConstant:26],
        [done.heightAnchor constraintEqualToConstant:26],
        [scroll.topAnchor constraintEqualToAnchor:self.heading.bottomAnchor constant:16],
        [scroll.leadingAnchor constraintEqualToAnchor:self.heading.leadingAnchor],
        [self.openButton.widthAnchor constraintEqualToConstant:96],
        [self.removeButton.widthAnchor constraintEqualToConstant:72],
        [self.openButton.heightAnchor constraintEqualToConstant:28],
        [self.removeButton.heightAnchor constraintEqualToConstant:28],
        [scroll.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-18],
        [scroll.bottomAnchor constraintEqualToAnchor:self.openButton.topAnchor constant:-10],
        [self.openButton.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor constant:-14],
        [self.openButton.trailingAnchor constraintEqualToAnchor:scroll.trailingAnchor],
        [self.removeButton.leadingAnchor constraintEqualToAnchor:scroll.leadingAnchor],
        [self.removeButton.centerYAnchor constraintEqualToAnchor:self.openButton.centerYAnchor],
        [self.emptyLabel.centerXAnchor constraintEqualToAnchor:scroll.centerXAnchor],
        [self.emptyLabel.centerYAnchor constraintEqualToAnchor:scroll.centerYAnchor],
    ]];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(changed:) name:MRLibraryChanged object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(progressUpdated:) name:MREpisodeDownloadProgressNotification object:nil];
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(systemColorsChanged:) name:NSSystemColorsDidChangeNotification object:nil];
    [self reload];
}

- (void)systemColorsChanged:(NSNotification *)note
{
    if ([self.section isEqual:MRDownloads]) {
        for (NSUInteger i = 0; i < self.rows.count; i++) {
            NSView *view = [self.table viewAtColumn:0 row:(NSInteger)i makeIfNecessary:NO];
            if ([view isKindOfClass:[MRDownloadRowView class]]) {
                [(MRDownloadRowView *)view applyRecord:self.rows[i]];
            }
        }
    }
    [self updateActions];
}

- (void)selectSection:(MRLibraryButton *)button
{
    self.section = button.title;
    [self reload];
}

- (void)changed:(NSNotification *)note
{
    if ([self.section isEqual:note.object]) {
        [self reloadPreservingSelection:YES];
    }
}

- (void)progressUpdated:(NSNotification *)note
{
    if (![self.section isEqual:MRDownloads]) return;
    NSArray *targetId = note.object;
    if (!targetId) return;

    NSArray *latest = [MRLibrary records:MRDownloads];
    if (latest.count != self.rows.count) {
        [self reloadPreservingSelection:YES];
        return;
    }
    self.rows = latest;
    for (NSUInteger i = 0; i < self.rows.count; i++) {
        NSDictionary *rec = self.rows[i];
        if ([rec[@"id"] isEqual:targetId]) {
            NSView *view = [self.table viewAtColumn:0 row:(NSInteger)i makeIfNecessary:NO];
            if ([view isKindOfClass:[MRDownloadRowView class]]) {
                [(MRDownloadRowView *)view applyRecord:rec];
            }
            if ((NSInteger)i == self.table.selectedRow) {
                [self updateActions];
            }
            break;
        }
    }
}

- (void)reload
{
    [self reloadPreservingSelection:NO];
}

- (void)reloadPreservingSelection:(BOOL)preserveSelection
{
    NSArray *previousId = nil;
    if (preserveSelection && self.table.selectedRow >= 0 && self.table.selectedRow < (NSInteger)self.rows.count) {
        previousId = self.rows[self.table.selectedRow][@"id"];
    }

    self.heading.stringValue = self.section;
    for (MRLibraryButton *button in self.sectionButtons) button.emphasized = [button.title isEqual:self.section];
    self.rows = [MRLibrary records:self.section];
    [self.table reloadData];

    if (previousId) {
        NSUInteger idx = [[self.rows valueForKey:@"id"] indexOfObject:previousId];
        if (idx != NSNotFound) {
            [self.table selectRowIndexes:[NSIndexSet indexSetWithIndex:idx] byExtendingSelection:NO];
        } else {
            [self.table deselectAll:nil];
        }
    } else {
        [self.table deselectAll:nil];
    }

    self.emptyLabel.stringValue = [@"暂无" stringByAppendingString:self.section];
    self.emptyLabel.hidden = self.rows.count > 0;
    [self updateActions];
}

- (NSInteger)numberOfRowsInTableView:(NSTableView *)tableView { return self.rows.count; }

- (NSView *)tableView:(NSTableView *)tableView viewForTableColumn:(NSTableColumn *)column row:(NSInteger)row
{
    NSDictionary *record = self.rows[row];
    if ([self.section isEqual:MRDownloads]) {
        MRDownloadRowView *cell = [[MRDownloadRowView alloc] init];
        [cell applyRecord:record];
        NSString *logo = record[@"logo"] ?: record[@"episode"][@"logo"];
        [[MRTVBoxSourceManager sharedManager] loadImageWithURLString:logo completion:^(NSImage *image) {
            cell.poster.image = image;
        }];
        __weak typeof(self) weakSelf = self;
        cell.onPrimaryAction = ^(NSDictionary *rec) {
            [weakSelf performPrimaryDownloadAction:rec];
        };
        cell.onDeleteAction = ^(NSDictionary *rec) {
            [MREpisodeDownload remove:rec];
        };
        return cell;
    }

    NSView *cell = [[NSView alloc] init];
    NSImageView *poster = [[NSImageView alloc] init];
    poster.wantsLayer = YES;
    poster.layer.masksToBounds = YES;
    poster.layer.cornerRadius = 4;
    poster.layer.backgroundColor = [NSColor colorWithWhite:1 alpha:0.08].CGColor;
    poster.imageScaling = NSImageScaleAxesIndependently;
    [[MRTVBoxSourceManager sharedManager] loadImageWithURLString:(record[@"logo"] ?: record[@"episode"][@"logo"]) completion:^(NSImage *image) {
        poster.image = image;
    }];
    NSTextField *title = [NSTextField labelWithString:record[@"title"] ?: @""];
    title.font = [NSFont systemFontOfSize:14 weight:NSFontWeightSemibold];
    NSString *detail = record[@"subtitle"] ?: @"";
    if ([self.section isEqual:MRHistory]) {
        NSString *prefix = [(record[@"title"] ?: @"") stringByAppendingString:@" - "];
        if ([detail hasPrefix:prefix]) detail = [detail substringFromIndex:prefix.length];
    }
    NSString *site = record[@"site"] ?: @"";
    NSString *caption = detail.length ? [NSString stringWithFormat:@"%@  ·  %@", site, detail] : site;
    NSTextField *subtitle = [NSTextField labelWithString:caption];
    subtitle.font = [NSFont systemFontOfSize:12];
    subtitle.textColor = NSColor.secondaryLabelColor;
    for (NSView *v in @[poster, title, subtitle]) {
        v.translatesAutoresizingMaskIntoConstraints = NO;
        [cell addSubview:v];
    }
    [NSLayoutConstraint activateConstraints:@[
        [poster.leadingAnchor constraintEqualToAnchor:cell.leadingAnchor constant:6],
        [poster.centerYAnchor constraintEqualToAnchor:cell.centerYAnchor],
        [poster.widthAnchor constraintEqualToConstant:36],
        [poster.heightAnchor constraintEqualToConstant:52],
        [title.leadingAnchor constraintEqualToAnchor:poster.trailingAnchor constant:12],
        [title.topAnchor constraintEqualToAnchor:poster.topAnchor constant:6],
        [title.trailingAnchor constraintEqualToAnchor:cell.trailingAnchor constant:-6],
        [subtitle.leadingAnchor constraintEqualToAnchor:title.leadingAnchor],
        [subtitle.trailingAnchor constraintEqualToAnchor:title.trailingAnchor],
        [subtitle.topAnchor constraintEqualToAnchor:title.bottomAnchor constant:4],
    ]];
    return cell;
}

- (void)tableViewSelectionDidChange:(NSNotification *)notification
{
    [self updateActions];
}

- (void)updateActions
{
    NSInteger row = self.table.selectedRow;
    self.removeButton.enabled = self.openButton.enabled = (row >= 0 && row < (NSInteger)self.rows.count);
    self.openButton.title = @"打开";
    [self.openButton setSymbol:@"arrow.up.forward"];
    self.openButton.accentColor = nil;
    self.openButton.emphasized = YES;

    if (row >= 0 && row < (NSInteger)self.rows.count && [self.section isEqual:MRDownloads]) {
        NSDictionary *record = self.rows[row];
        MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:record];
        self.openButton.enabled = YES;
        switch (state) {
            case MREpisodeDownloadStateCompleted:
                self.openButton.title = @"本地播放";
                [self.openButton setSymbol:@"play.fill"];
                self.openButton.emphasized = NO;
                self.openButton.accentColor = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];
                break;
            case MREpisodeDownloadStateQueued:
            case MREpisodeDownloadStateDownloading:
                self.openButton.title = @"暂停";
                [self.openButton setSymbol:@"pause.fill"];
                self.openButton.accentColor = nil;
                self.openButton.emphasized = YES;
                break;
            case MREpisodeDownloadStatePaused:
                self.openButton.title = @"继续";
                [self.openButton setSymbol:@"play.fill"];
                self.openButton.emphasized = NO;
                self.openButton.accentColor = [NSColor colorWithRed:1.00 green:0.65 blue:0.15 alpha:1.0];
                break;
            case MREpisodeDownloadStateFailed:
            default:
                self.openButton.title = @"重试";
                [self.openButton setSymbol:@"arrow.clockwise"];
                self.openButton.emphasized = NO;
                self.openButton.accentColor = [NSColor colorWithRed:1.00 green:0.32 blue:0.28 alpha:1.0];
                break;
        }
    }
}

- (void)performPrimaryDownloadAction:(NSDictionary *)record
{
    if (!record) return;
    MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:record];
    switch (state) {
        case MREpisodeDownloadStateCompleted:
            [self close];
            if (self.onOpen) self.onOpen(MRDownloads, record);
            break;
        case MREpisodeDownloadStateQueued:
        case MREpisodeDownloadStateDownloading:
            [MREpisodeDownload pause:record];
            break;
        case MREpisodeDownloadStatePaused:
        case MREpisodeDownloadStateFailed:
        default:
            [MREpisodeDownload resume:record];
            break;
    }
}

- (void)close { [self.presentingViewController dismissViewController:self]; }

- (void)open
{
    if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.rows.count) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    if ([self.section isEqual:MRDownloads]) {
        [self performPrimaryDownloadAction:record];
        return;
    }
    [self close];
    if (self.onOpen) self.onOpen(self.section, record);
}

- (void)remove
{
    if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.rows.count) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    if ([self.section isEqual:MRDownloads]) [MREpisodeDownload remove:record];
    else [MRLibrary remove:record[@"id"] section:self.section];
}

@end
