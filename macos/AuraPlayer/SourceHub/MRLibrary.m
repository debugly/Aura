#import "MRLibrary.h"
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
@property (nonatomic, strong) NSPopUpButton *sections;
@property (nonatomic, strong) NSTableView *table;
@property (nonatomic, strong) NSTextField *emptyLabel;
@property (nonatomic, strong) NSButton *openButton;
@property (nonatomic, strong) NSButton *removeButton;
@property (nonatomic, copy) NSArray *rows;
@end

@implementation MRLibraryController
- (void)loadView
{
    self.view = [[NSView alloc] initWithFrame:NSMakeRect(0, 0, 640, 400)];
    self.sections = [[NSPopUpButton alloc] init];
    [self.sections addItemsWithTitles:@[MRFavorites, MRHistory, MRDownloads]];
    self.sections.target = self;
    self.sections.action = @selector(reload);
    NSButton *done = [NSButton buttonWithTitle:@"完成" target:self action:@selector(close)];
    done.keyEquivalent = @"\e";
    self.table = [[NSTableView alloc] init];
    self.table.rowHeight = 34;
    self.table.usesAlternatingRowBackgroundColors = YES;
    self.table.allowsColumnReordering = NO;
    for (NSArray *column in @[@[@"title", @"影片", @250], @[@"subtitle", @"详情", @200], @[@"site", @"站点", @105]]) {
        NSTableColumn *col = [[NSTableColumn alloc] initWithIdentifier:column[0]];
        col.title = column[1];
        col.width = [column[2] doubleValue];
        [self.table addTableColumn:col];
    }
    self.table.delegate = self;
    self.table.dataSource = self;
    self.table.target = self;
    self.table.doubleAction = @selector(open);
    NSScrollView *scroll = [[NSScrollView alloc] init];
    scroll.hasVerticalScroller = YES;
    scroll.documentView = self.table;
    self.emptyLabel = [NSTextField labelWithString:@""];
    self.emptyLabel.textColor = NSColor.secondaryLabelColor;
    self.openButton = [NSButton buttonWithTitle:@"打开" target:self action:@selector(open)];
    self.removeButton = [NSButton buttonWithTitle:@"移除" target:self action:@selector(remove)];
    for (NSView *v in @[self.sections, done, scroll, self.emptyLabel, self.openButton, self.removeButton]) {
        v.translatesAutoresizingMaskIntoConstraints = NO;
        [self.view addSubview:v];
    }
    [NSLayoutConstraint activateConstraints:@[
        [self.sections.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor constant:20],
        [self.sections.topAnchor constraintEqualToAnchor:self.view.topAnchor constant:16],
        [done.centerYAnchor constraintEqualToAnchor:self.sections.centerYAnchor],
        [done.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-20],
        [scroll.topAnchor constraintEqualToAnchor:self.sections.bottomAnchor constant:12],
        [scroll.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor constant:18],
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
- (void)changed:(NSNotification *)note
{
    if ([self.sections.titleOfSelectedItem isEqual:note.object]) [self reload];
}
- (void)reload
{
    self.rows = [MRLibrary records:self.sections.titleOfSelectedItem];
    [self.table deselectAll:nil];
    [self.table reloadData];
    self.emptyLabel.stringValue = [@"暂无" stringByAppendingString:self.sections.titleOfSelectedItem];
    self.emptyLabel.hidden = self.rows.count > 0;
    [self updateActions];
}
- (NSInteger)numberOfRowsInTableView:(NSTableView *)tableView { return self.rows.count; }
- (id)tableView:(NSTableView *)tableView objectValueForTableColumn:(NSTableColumn *)column row:(NSInteger)row
{
    NSDictionary *record = self.rows[row];
    if ([self.sections.titleOfSelectedItem isEqual:MRDownloads] && [column.identifier isEqual:@"subtitle"]) {
        if ([record[@"subtitle"] isEqual:@"下载中…"] && ![MREpisodeDownload isActive:record]) return @"下载中断";
        if (record[@"file"] && ![MREpisodeDownload localURL:record[@"episode"]]) return @"本地文件缺失";
    }
    return record[column.identifier];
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
    if (row >= 0 && [self.sections.titleOfSelectedItem isEqual:MRDownloads]) {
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
    if ([self.sections.titleOfSelectedItem isEqual:MRDownloads] && ![MREpisodeDownload localURL:record[@"episode"]]) {
        [MREpisodeDownload start:record[@"episode"]];
        return;
    }
    [self close];
    if (self.onOpen) self.onOpen(self.sections.titleOfSelectedItem, record);
}
- (void)remove
{
    if (self.table.selectedRow < 0) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    if ([self.sections.titleOfSelectedItem isEqual:MRDownloads]) [MREpisodeDownload remove:record];
    else [MRLibrary remove:record[@"id"] section:self.sections.titleOfSelectedItem];
}
@end
