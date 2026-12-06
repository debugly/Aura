#import "MRLibrary.h"
#import "MRLibraryButton.h"
#import "MRTVBoxSourceManager.h"
#import "MREpisodeDownload.h"

NSString *const MRHistory = @"播放历史";
NSString *const MRFavorites = @"我的收藏";
static NSString *const MRLibraryChanged = @"MRLibraryChanged";

@implementation MRLibrary
+ (NSDictionary *)recordForVod:(MRTVBoxVodItem *)vod site:(MRTVBoxSite *)site
{
    return @{@"id": @[site.api, site.key, vod.vodId], @"title": vod.vodName,
             @"site": site.name, @"type": @(site.type), @"logo": vod.vodPic ?: @"",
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

+ (void)update:(NSArray *)identity record:(NSDictionary *)record section:(NSString *)section
{
    NSMutableArray *rows = [[self records:section] mutableCopy];
    NSUInteger index = [[rows valueForKey:@"id"] indexOfObject:identity];
    if (index != NSNotFound) [rows removeObjectAtIndex:index];
    if (record) [rows insertObject:record atIndex:0];
    if ([section isEqual:MRHistory] && rows.count > 200) [rows removeLastObject];
    [[NSUserDefaults standardUserDefaults] setObject:rows forKey:[@"Aura.Library." stringByAppendingString:section]];
    [[NSNotificationCenter defaultCenter] postNotificationName:MRLibraryChanged object:section];
}
+ (void)save:(NSDictionary *)record section:(NSString *)section
{
    [self update:record[@"id"] record:record section:section];
}
+ (void)remove:(NSArray *)identity section:(NSString *)section
{
    [self update:identity record:nil section:section];
}
@end

@interface MRLibraryController () <NSTableViewDataSource,NSTableViewDelegate>
@property (nonatomic, copy) NSString *section;
@property (nonatomic, copy) NSArray<MRLibraryButton *> *sectionButtons;
@property (nonatomic, strong) NSTextField *heading;
@property (nonatomic, strong) NSTableView *table;
@property (nonatomic, strong) NSTextField *emptyLabel;
@property (nonatomic, strong) NSButton *openButton;
@property (nonatomic, strong) NSButton *removeButton;
@property (nonatomic, copy) NSArray *rows;
@end

@implementation MRLibraryController
- (void)loadView
{
    self.view = [[NSView alloc] initWithFrame:NSMakeRect(0, 0, 692, 370)];
    self.view.appearance = [NSAppearance appearanceNamed:NSAppearanceNameDarkAqua];
    self.view.wantsLayer = YES;
    self.view.layer.backgroundColor = [NSColor colorWithRed:0.09 green:0.10 blue:0.12 alpha:1].CGColor;
    NSView *rail = [[NSView alloc] init];
    rail.wantsLayer = YES;
    rail.layer.backgroundColor = [NSColor colorWithRed:0.115 green:0.13 blue:0.16 alpha:1].CGColor;
    NSTextField *libraryTitle = [NSTextField labelWithString:@"个人资料库"];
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
    MRLibraryButton *done = [MRLibraryButton buttonWithTitle:@"" symbol:@"xmark" target:self action:@selector(close)];
    done.toolTip = @"关闭资料库";
    done.accessibilityLabel = done.toolTip;
    done.keyEquivalent = @"\e";
    self.table = [[NSTableView alloc] init];
    self.table.headerView = nil;
    self.table.backgroundColor = NSColor.clearColor;
    self.table.rowHeight = 64;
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
    scroll.hasVerticalScroller = YES;
    scroll.drawsBackground = NO;
    scroll.documentView = self.table;
    self.emptyLabel = [NSTextField labelWithString:@""];
    self.emptyLabel.textColor = NSColor.secondaryLabelColor;
    self.openButton = [MRLibraryButton buttonWithTitle:@"打开" symbol:@"arrow.up.forward" target:self action:@selector(open)];
    self.removeButton = [MRLibraryButton buttonWithTitle:@"移除" symbol:@"trash" target:self action:@selector(remove)];
    for (NSView *v in @[rail, libraryTitle, navigation, self.heading, done, scroll, self.emptyLabel, self.openButton, self.removeButton]) {
        v.translatesAutoresizingMaskIntoConstraints = NO;
        [self.view addSubview:v];
    }
    [NSLayoutConstraint activateConstraints:@[
        [rail.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
        [rail.topAnchor constraintEqualToAnchor:self.view.topAnchor],
        [rail.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor],
        [rail.widthAnchor constraintEqualToConstant:152],
        [libraryTitle.leadingAnchor constraintEqualToAnchor:rail.leadingAnchor constant:18],
        [libraryTitle.topAnchor constraintEqualToAnchor:rail.topAnchor constant:22],
        [navigation.leadingAnchor constraintEqualToAnchor:rail.leadingAnchor constant:16],
        [navigation.topAnchor constraintEqualToAnchor:libraryTitle.bottomAnchor constant:21],
        [self.heading.leadingAnchor constraintEqualToAnchor:rail.trailingAnchor constant:22],
        [self.heading.centerYAnchor constraintEqualToAnchor:libraryTitle.centerYAnchor],
        [done.centerYAnchor constraintEqualToAnchor:self.heading.centerYAnchor],
        [done.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-18],
        [done.widthAnchor constraintEqualToConstant:28],
        [done.heightAnchor constraintEqualToConstant:28],
        [scroll.topAnchor constraintEqualToAnchor:self.heading.bottomAnchor constant:18],
        [scroll.leadingAnchor constraintEqualToAnchor:self.heading.leadingAnchor],
        [self.openButton.widthAnchor constraintEqualToConstant:92],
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
    [self reload];
}
- (void)selectSection:(MRLibraryButton *)button
{
    self.section = button.title;
    [self reload];
}
- (void)changed:(NSNotification *)note
{
    if ([self.section isEqual:note.object]) [self reload];
}
- (void)reload
{
    self.heading.stringValue = self.section;
    for (MRLibraryButton *button in self.sectionButtons) button.emphasized = [button.title isEqual:self.section];
    self.rows = [MRLibrary records:self.section];
    [self.table deselectAll:nil];
    [self.table reloadData];
    self.emptyLabel.stringValue = [@"暂无" stringByAppendingString:self.section];
    self.emptyLabel.hidden = self.rows.count > 0;
    [self updateActions];
}
- (NSInteger)numberOfRowsInTableView:(NSTableView *)tableView { return self.rows.count; }
- (NSView *)tableView:(NSTableView *)tableView viewForTableColumn:(NSTableColumn *)column row:(NSInteger)row
{
    NSDictionary *record = self.rows[row];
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
    NSTextField *title = [NSTextField labelWithString:record[@"title"]];
    title.font = [NSFont systemFontOfSize:14 weight:NSFontWeightSemibold];
    NSString *detail = record[@"subtitle"];
    if ([self.section isEqual:MRDownloads]) {
        if ([detail isEqual:@"下载中…"] && ![MREpisodeDownload isActive:record]) detail = @"下载中断";
        if (record[@"file"] && ![MREpisodeDownload localURL:record[@"episode"]]) detail = @"本地文件缺失";
    } else if ([self.section isEqual:MRHistory]) {
        NSString *prefix = [record[@"title"] stringByAppendingString:@" - "];
        if ([detail hasPrefix:prefix]) detail = [detail substringFromIndex:prefix.length];
    }
    NSString *caption = detail.length ? [NSString stringWithFormat:@"%@  ·  %@", record[@"site"], detail] : record[@"site"];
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
    self.removeButton.enabled = self.openButton.enabled = row >= 0;
    self.openButton.title = @"打开";
    if (row >= 0 && [self.section isEqual:MRDownloads]) {
        NSDictionary *record = self.rows[row];
        self.openButton.enabled = ![MREpisodeDownload isActive:record];
        self.openButton.title = [MREpisodeDownload localURL:record[@"episode"]] ? @"播放" : @"重新下载";
    }
}
- (void)close { [self.presentingViewController dismissViewController:self]; }
- (void)open
{
    if (self.table.selectedRow < 0) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    if ([self.section isEqual:MRDownloads] && ![MREpisodeDownload localURL:record[@"episode"]]) {
        [MREpisodeDownload start:record[@"episode"]];
        return;
    }
    [self close];
    if (self.onOpen) self.onOpen(self.section, record);
}
- (void)remove
{
    if (self.table.selectedRow < 0) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    if ([self.section isEqual:MRDownloads]) [MREpisodeDownload remove:record];
    else [MRLibrary remove:record[@"id"] section:self.section];
}
@end
