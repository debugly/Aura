#import "MRLibrary.h"
#import "MRLibraryButton.h"
#import "MRTVBoxSourceManager.h"
#import "MREpisodeDownload.h"
#import "MRRemoteCastServer.h"

NSString *const MRHistory = @"播放历史";
NSString *const MRFavorites = @"我的收藏";
NSString *const MRLibraryChanged = @"MRLibraryChanged";
static NSString *const MRRemoteControl = @"远程控制";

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

// ==================== Download Album Grouping Model & Row Views ====================

static NSString *MRDownloadAlbumTitleForRecord(NSDictionary *record)
{
    NSDictionary *ep = [record[@"episode"] isKindOfClass:[NSDictionary class]] ? record[@"episode"] : nil;
    NSString *vodTitle = [ep[@"title"] isKindOfClass:[NSString class]] ? ep[@"title"] : nil;
    if (vodTitle.length > 0) return vodTitle;
    NSString *rawTitle = [record[@"title"] isKindOfClass:[NSString class]] ? record[@"title"] : @"";
    NSRange sep = [rawTitle rangeOfString:@" - "];
    if (sep.location != NSNotFound && sep.location > 0) {
        return [rawTitle substringToIndex:sep.location];
    }
    return rawTitle.length > 0 ? rawTitle : @"离线专辑";
}

static NSString *MRDownloadAlbumKeyForRecord(NSDictionary *record)
{
    NSDictionary *ep = [record[@"episode"] isKindOfClass:[NSDictionary class]] ? record[@"episode"] : nil;
    NSArray *epId = [ep[@"id"] isKindOfClass:[NSArray class]] ? ep[@"id"] : nil;
    if (epId.count > 0) {
        NSMutableArray<NSString *> *parts = [NSMutableArray arrayWithCapacity:epId.count];
        for (id obj in epId) [parts addObject:[obj description] ?: @""];
        return [parts componentsJoinedByString:@"|"];
    }
    NSArray *recId = [record[@"id"] isKindOfClass:[NSArray class]] ? record[@"id"] : nil;
    if (recId.count >= 3) {
        NSMutableArray<NSString *> *parts = [NSMutableArray arrayWithCapacity:3];
        for (NSUInteger i = 0; i < 3; i++) [parts addObject:[recId[i] description] ?: @""];
        return [parts componentsJoinedByString:@"|"];
    }
    return [@"title:" stringByAppendingString:MRDownloadAlbumTitleForRecord(record)];
}

static NSString *MRDownloadEpisodeLabelForRecord(NSDictionary *record, NSString *albumTitle)
{
    NSDictionary *ep = [record[@"episode"] isKindOfClass:[NSDictionary class]] ? record[@"episode"] : nil;
    NSString *epTitle = [ep[@"episodeTitle"] isKindOfClass:[NSString class]] ? ep[@"episodeTitle"] : nil;
    if (epTitle.length > 0) return epTitle;
    NSString *rawTitle = [record[@"title"] isKindOfClass:[NSString class]] ? record[@"title"] : @"";
    if (albumTitle.length > 0) {
        NSString *prefix = [albumTitle stringByAppendingString:@" - "];
        if ([rawTitle hasPrefix:prefix] && rawTitle.length > prefix.length) {
            return [rawTitle substringFromIndex:prefix.length];
        }
    }
    return rawTitle.length > 0 ? rawTitle : @"离线剧集";
}

static NSString *MRFormatDownloadSize(long long bytes)
{
    if (bytes <= 0) return @"0 B";
    double val = (double)bytes;
    if (val < 1024.0) return [NSString stringWithFormat:@"%lld B", bytes];
    if (val < 1024.0 * 1024.0) return [NSString stringWithFormat:@"%.1f KB", val / 1024.0];
    if (val < 1024.0 * 1024.0 * 1024.0) return [NSString stringWithFormat:@"%.1f MB", val / (1024.0 * 1024.0)];
    return [NSString stringWithFormat:@"%.2f GB", val / (1024.0 * 1024.0 * 1024.0)];
}

@interface MRDownloadAlbumGroup : NSObject
@property (nonatomic, copy) NSString *albumKey;
@property (nonatomic, copy) NSString *title;
@property (nonatomic, copy) NSString *site;
@property (nonatomic, copy) NSString *logo;
@property (nonatomic, strong) NSMutableArray<NSDictionary *> *records;
@property (nonatomic) NSInteger completedCount;
@property (nonatomic) NSInteger activeCount;
@property (nonatomic) NSInteger pausedCount;
@property (nonatomic) NSInteger failedCount;
@property (nonatomic) long long totalDownloadedBytes;
@property (nonatomic) double aggregateProgress;
@end

@implementation MRDownloadAlbumGroup
- (instancetype)init {
    self = [super init];
    if (self) {
        _records = [NSMutableArray array];
    }
    return self;
}
@end

@interface MRDownloadDisplayItem : NSObject
@property (nonatomic) BOOL isAlbum;
@property (nonatomic, strong) MRDownloadAlbumGroup *album;
@property (nonatomic, strong) NSDictionary *record;
@property (nonatomic, copy) NSString *albumKey;
@property (nonatomic, copy) NSString *rowKey;
@end

@implementation MRDownloadDisplayItem
@end

static NSArray<MRDownloadAlbumGroup *> *MRGroupDownloadRecordsByAlbum(NSArray<NSDictionary *> *records)
{
    NSMutableArray<MRDownloadAlbumGroup *> *groups = [NSMutableArray array];
    NSMutableDictionary<NSString *, MRDownloadAlbumGroup *> *byKey = [NSMutableDictionary dictionary];
    for (NSDictionary *rec in records) {
        if (![rec isKindOfClass:[NSDictionary class]]) continue;
        NSString *key = MRDownloadAlbumKeyForRecord(rec);
        MRDownloadAlbumGroup *g = byKey[key];
        if (!g) {
            g = [[MRDownloadAlbumGroup alloc] init];
            g.albumKey = key;
            g.title = MRDownloadAlbumTitleForRecord(rec);
            g.site = [rec[@"site"] isKindOfClass:[NSString class]] ? rec[@"site"] : @"";
            NSDictionary *ep = [rec[@"episode"] isKindOfClass:[NSDictionary class]] ? rec[@"episode"] : nil;
            g.logo = ([rec[@"logo"] isKindOfClass:[NSString class]] && [rec[@"logo"] length] > 0)
                ? rec[@"logo"]
                : ([ep[@"logo"] isKindOfClass:[NSString class]] ? ep[@"logo"] : @"");
            byKey[key] = g;
            [groups addObject:g];
        }
        [g.records addObject:rec];
        MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:rec];
        if (state == MREpisodeDownloadStateCompleted) {
            g.completedCount++;
        } else if (state == MREpisodeDownloadStateQueued || state == MREpisodeDownloadStateDownloading) {
            g.activeCount++;
        } else if (state == MREpisodeDownloadStatePaused) {
            g.pausedCount++;
        } else {
            g.failedCount++;
        }
        NSNumber *dl = rec[@"downloadedBytes"];
        if ([dl isKindOfClass:[NSNumber class]]) {
            g.totalDownloadedBytes += MAX(0LL, dl.longLongValue);
        }
    }
    for (MRDownloadAlbumGroup *g in groups) {
        [g.records sortUsingComparator:^NSComparisonResult(NSDictionary *a, NSDictionary *b) {
            NSDictionary *epA = [a[@"episode"] isKindOfClass:[NSDictionary class]] ? a[@"episode"] : nil;
            NSDictionary *epB = [b[@"episode"] isKindOfClass:[NSDictionary class]] ? b[@"episode"] : nil;
            NSNumber *idxA = [epA[@"episodeIndex"] isKindOfClass:[NSNumber class]] ? epA[@"episodeIndex"] : nil;
            NSNumber *idxB = [epB[@"episodeIndex"] isKindOfClass:[NSNumber class]] ? epB[@"episodeIndex"] : nil;
            if (idxA && idxB) {
                NSComparisonResult cmp = [idxA compare:idxB];
                if (cmp != NSOrderedSame) return cmp;
            }
            NSString *lblA = MRDownloadEpisodeLabelForRecord(a, g.title);
            NSString *lblB = MRDownloadEpisodeLabelForRecord(b, g.title);
            return [lblA localizedStandardCompare:lblB];
        }];
        double sum = 0.0;
        for (NSDictionary *rec in g.records) {
            MREpisodeDownloadState st = [MREpisodeDownload stateForRecord:rec];
            sum += (st == MREpisodeDownloadStateCompleted) ? 1.0 : MAX(0.0, MIN(1.0, [MREpisodeDownload progressForRecord:rec]));
        }
        g.aggregateProgress = g.records.count > 0 ? (sum / (double)g.records.count) : 0.0;
    }
    return groups;
}

@interface MRDownloadAlbumRowView : NSView
@property (nonatomic, copy) NSString *albumKey;
@property (nonatomic, strong) MRDownloadAlbumGroup *album;
@property (nonatomic, strong) NSImageView *chevronView;
@property (nonatomic, strong) NSImageView *poster;
@property (nonatomic, strong) NSTextField *titleLabel;
@property (nonatomic, strong) NSTextField *subtitleLabel;
@property (nonatomic, strong) NSView *progressTrack;
@property (nonatomic, strong) NSView *progressFill;
@property (nonatomic, strong) NSLayoutConstraint *progressWidthConstraint;
@property (nonatomic, strong) MRLibraryButton *deleteButton;
@property (nonatomic, copy) void (^onDeleteAlbum)(MRDownloadAlbumGroup *album);
- (void)applyAlbum:(MRDownloadAlbumGroup *)album expanded:(BOOL)expanded;
@end

@implementation MRDownloadAlbumRowView

- (instancetype)initWithFrame:(NSRect)frameRect
{
    self = [super initWithFrame:frameRect];
    if (self) {
        self.chevronView = [[NSImageView alloc] init];
        self.chevronView.imageScaling = NSImageScaleProportionallyDown;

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

        self.deleteButton = [MRLibraryButton buttonWithTitle:@"" symbol:@"trash" target:self action:@selector(deleteClicked)];
        self.deleteButton.toolTip = @"删除整部专辑缓存";

        for (NSView *v in @[self.chevronView, self.poster, self.titleLabel, self.subtitleLabel, self.progressTrack, self.deleteButton]) {
            v.translatesAutoresizingMaskIntoConstraints = NO;
            [self addSubview:v];
        }

        self.progressWidthConstraint = [self.progressFill.widthAnchor constraintEqualToAnchor:self.progressTrack.widthAnchor multiplier:0.02];

        [NSLayoutConstraint activateConstraints:@[
            [self.chevronView.leadingAnchor constraintEqualToAnchor:self.leadingAnchor constant:6],
            [self.chevronView.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.chevronView.widthAnchor constraintEqualToConstant:14],
            [self.chevronView.heightAnchor constraintEqualToConstant:14],

            [self.poster.leadingAnchor constraintEqualToAnchor:self.chevronView.trailingAnchor constant:6],
            [self.poster.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.poster.widthAnchor constraintEqualToConstant:38],
            [self.poster.heightAnchor constraintEqualToConstant:54],

            [self.deleteButton.trailingAnchor constraintEqualToAnchor:self.trailingAnchor constant:-6],
            [self.deleteButton.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.deleteButton.widthAnchor constraintEqualToConstant:28],
            [self.deleteButton.heightAnchor constraintEqualToConstant:28],

            [self.titleLabel.leadingAnchor constraintEqualToAnchor:self.poster.trailingAnchor constant:12],
            [self.titleLabel.trailingAnchor constraintEqualToAnchor:self.deleteButton.leadingAnchor constant:-10],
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

- (void)applyAlbum:(MRDownloadAlbumGroup *)album expanded:(BOOL)expanded
{
    self.album = album;
    self.albumKey = album.albumKey;

    if (@available(macOS 11.0, *)) {
        NSString *sym = expanded ? @"chevron.down" : @"chevron.right";
        NSImageSymbolConfiguration *cfg = [NSImageSymbolConfiguration configurationWithPointSize:11 weight:NSFontWeightSemibold];
        NSImage *img = [[NSImage imageWithSystemSymbolName:sym accessibilityDescription:nil] imageWithSymbolConfiguration:cfg];
        self.chevronView.image = img;
        self.chevronView.contentTintColor = expanded ? [NSColor controlAccentColor] : NSColor.secondaryLabelColor;
    }

    self.titleLabel.stringValue = album.title.length ? album.title : @"离线专辑";

    NSInteger total = (NSInteger)album.records.count;
    BOOL allDone = (total > 0 && album.completedCount == total);
    NSColor *emerald = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];
    NSColor *amber = [NSColor colorWithRed:1.00 green:0.65 blue:0.15 alpha:1.0];
    NSColor *crimson = [NSColor colorWithRed:1.00 green:0.32 blue:0.28 alpha:1.0];

    if (allDone) {
        NSMutableArray<NSString *> *parts = [NSMutableArray array];
        [parts addObject:[NSString stringWithFormat:@"共 %ld 集", (long)total]];
        [parts addObject:@"全部已离线"];
        if (album.totalDownloadedBytes > 0) [parts addObject:MRFormatDownloadSize(album.totalDownloadedBytes)];
        if (album.site.length > 0) [parts addObject:album.site];
        self.subtitleLabel.stringValue = [parts componentsJoinedByString:@"  ·  "];
        self.subtitleLabel.textColor = emerald;
        self.progressTrack.hidden = YES;
    } else {
        NSMutableArray<NSString *> *parts = [NSMutableArray array];
        [parts addObject:[NSString stringWithFormat:@"共 %ld 集", (long)total]];
        if (album.completedCount > 0) [parts addObject:[NSString stringWithFormat:@"已离线 %ld", (long)album.completedCount]];
        if (album.activeCount > 0) [parts addObject:[NSString stringWithFormat:@"下载中 %ld", (long)album.activeCount]];
        if (album.pausedCount > 0) [parts addObject:[NSString stringWithFormat:@"暂停 %ld", (long)album.pausedCount]];
        if (album.failedCount > 0) [parts addObject:[NSString stringWithFormat:@"失败 %ld", (long)album.failedCount]];
        if (album.totalDownloadedBytes > 0) [parts addObject:MRFormatDownloadSize(album.totalDownloadedBytes)];
        self.subtitleLabel.stringValue = [parts componentsJoinedByString:@"  ·  "];

        NSColor *statusColor = album.activeCount > 0 ? [NSColor controlAccentColor]
            : (album.pausedCount > 0 ? amber : crimson);
        self.subtitleLabel.textColor = statusColor;
        self.progressTrack.hidden = NO;
        double clamped = MAX(0.02, MIN(1.0, album.aggregateProgress));
        self.progressWidthConstraint.active = NO;
        self.progressWidthConstraint = [self.progressFill.widthAnchor constraintEqualToAnchor:self.progressTrack.widthAnchor
                                                                                 multiplier:(CGFloat)clamped];
        self.progressWidthConstraint.active = YES;
        dispatch_block_t applyColor = ^{
            self.progressFill.layer.backgroundColor = statusColor.CGColor;
        };
        if (@available(macOS 11.0, *)) {
            [self.effectiveAppearance performAsCurrentDrawingAppearance:applyColor];
        } else {
            applyColor();
        }
    }
}

- (void)deleteClicked
{
    if (self.onDeleteAlbum && self.album) {
        self.onDeleteAlbum(self.album);
    }
}

@end

// ==================== Dedicated Download Episode Row Cell (Live Progress + Pause/Continue/Retry/Play) ====================

@interface MRDownloadRowView : NSView
@property (nonatomic, copy) NSArray *recordId;
@property (nonatomic, copy) NSString *albumTitle;
@property (nonatomic, strong) NSDictionary *record;
@property (nonatomic, strong) NSView *accentBar;
@property (nonatomic, strong) NSTextField *titleLabel;
@property (nonatomic, strong) NSTextField *subtitleLabel;
@property (nonatomic, strong) NSView *progressTrack;
@property (nonatomic, strong) NSView *progressFill;
@property (nonatomic, strong) NSLayoutConstraint *progressWidthConstraint;
@property (nonatomic, strong) MRLibraryButton *actionButton;
@property (nonatomic, strong) MRLibraryButton *deleteButton;
@property (nonatomic, copy) void (^onPrimaryAction)(NSDictionary *record);
@property (nonatomic, copy) void (^onDeleteAction)(NSDictionary *record);
- (void)applyRecord:(NSDictionary *)record albumTitle:(NSString *)albumTitle;
@end

@implementation MRDownloadRowView

- (instancetype)initWithFrame:(NSRect)frameRect
{
    self = [super initWithFrame:frameRect];
    if (self) {
        self.accentBar = [[NSView alloc] init];
        self.accentBar.wantsLayer = YES;
        self.accentBar.layer.cornerRadius = 1.5;

        self.titleLabel = [NSTextField labelWithString:@""];
        self.titleLabel.font = [NSFont systemFontOfSize:13 weight:NSFontWeightSemibold];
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

        for (NSView *v in @[self.accentBar, self.titleLabel, self.subtitleLabel, self.progressTrack, self.actionButton, self.deleteButton]) {
            v.translatesAutoresizingMaskIntoConstraints = NO;
            [self addSubview:v];
        }

        self.progressWidthConstraint = [self.progressFill.widthAnchor constraintEqualToAnchor:self.progressTrack.widthAnchor multiplier:0.02];

        [NSLayoutConstraint activateConstraints:@[
            [self.accentBar.leadingAnchor constraintEqualToAnchor:self.leadingAnchor constant:28],
            [self.accentBar.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.accentBar.widthAnchor constraintEqualToConstant:3],
            [self.accentBar.heightAnchor constraintEqualToConstant:34],

            [self.deleteButton.trailingAnchor constraintEqualToAnchor:self.trailingAnchor constant:-6],
            [self.deleteButton.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.deleteButton.widthAnchor constraintEqualToConstant:28],
            [self.deleteButton.heightAnchor constraintEqualToConstant:28],

            [self.actionButton.trailingAnchor constraintEqualToAnchor:self.deleteButton.leadingAnchor constant:-6],
            [self.actionButton.centerYAnchor constraintEqualToAnchor:self.centerYAnchor],
            [self.actionButton.widthAnchor constraintEqualToConstant:28],
            [self.actionButton.heightAnchor constraintEqualToConstant:28],

            [self.titleLabel.leadingAnchor constraintEqualToAnchor:self.accentBar.trailingAnchor constant:12],
            [self.titleLabel.trailingAnchor constraintEqualToAnchor:self.actionButton.leadingAnchor constant:-10],
            [self.titleLabel.topAnchor constraintEqualToAnchor:self.topAnchor constant:8],

            [self.subtitleLabel.leadingAnchor constraintEqualToAnchor:self.titleLabel.leadingAnchor],
            [self.subtitleLabel.trailingAnchor constraintEqualToAnchor:self.titleLabel.trailingAnchor],
            [self.subtitleLabel.topAnchor constraintEqualToAnchor:self.titleLabel.bottomAnchor constant:3],

            [self.progressTrack.leadingAnchor constraintEqualToAnchor:self.titleLabel.leadingAnchor],
            [self.progressTrack.trailingAnchor constraintEqualToAnchor:self.titleLabel.trailingAnchor],
            [self.progressTrack.topAnchor constraintEqualToAnchor:self.subtitleLabel.bottomAnchor constant:5],
            [self.progressTrack.heightAnchor constraintEqualToConstant:3.5],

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
        [self applyRecord:self.record albumTitle:self.albumTitle];
    }
}

- (void)applyRecord:(NSDictionary *)record albumTitle:(NSString *)albumTitle
{
    self.record = record;
    self.recordId = record[@"id"];
    self.albumTitle = albumTitle;

    self.titleLabel.stringValue = MRDownloadEpisodeLabelForRecord(record, albumTitle);

    MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:record];
    double progress = [MREpisodeDownload progressForRecord:record];
    NSString *statusText = [MREpisodeDownload statusTextForRecord:record];
    self.subtitleLabel.stringValue = statusText;

    NSColor *emerald = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];
    NSColor *amber = [NSColor colorWithRed:1.00 green:0.65 blue:0.15 alpha:1.0];
    NSColor *crimson = [NSColor colorWithRed:1.00 green:0.32 blue:0.28 alpha:1.0];

    BOOL isRetrying = (state == MREpisodeDownloadStateDownloading && [statusText containsString:@"自动重试"]);

    if (state == MREpisodeDownloadStateCompleted) {
        self.accentBar.layer.backgroundColor = emerald.CGColor;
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
                self.accentBar.layer.backgroundColor = activeColor.CGColor;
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
            self.accentBar.layer.backgroundColor = amber.CGColor;
            self.subtitleLabel.textColor = amber;
            self.progressFill.layer.backgroundColor = amber.CGColor;
            [self.actionButton setSymbol:@"play.fill"];
            self.actionButton.emphasized = NO;
            self.actionButton.accentColor = amber;
            self.actionButton.toolTip = @"继续下载";
        } else {
            self.accentBar.layer.backgroundColor = crimson.CGColor;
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
@property (nonatomic, strong) NSScrollView *tableScroll;
@property (nonatomic, strong) NSTextField *emptyLabel;
@property (nonatomic, strong) MRLibraryButton *openButton;
@property (nonatomic, strong) MRLibraryButton *removeButton;
@property (nonatomic, strong) NSView *remoteContainer;
@property (nonatomic, strong) NSImageView *remoteQRView;
@property (nonatomic, strong) NSTextField *remoteDeviceLabel;
@property (nonatomic, strong) NSTextField *remoteAddrLabel;
@property (nonatomic, strong) NSTextField *remoteStatusLabel;
@property (nonatomic, copy) NSArray *rows;
@property (nonatomic, copy) NSArray<MRDownloadAlbumGroup *> *downloadAlbums;
@property (nonatomic, copy) NSArray<MRDownloadDisplayItem *> *downloadDisplayItems;
@property (nonatomic, strong) NSMutableSet<NSString *> *expandedAlbumKeys;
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
    for (NSArray *item in @[@[MRFavorites, @"bookmark"], @[MRHistory, @"clock"], @[MRDownloads, @"arrow.down.circle"], @[MRRemoteControl, @"qrcode"]]) {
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
    self.expandedAlbumKeys = [NSMutableSet set];
    self.table.delegate = self;
    self.table.dataSource = self;
    self.table.target = self;
    self.table.action = @selector(tableRowClicked);
    self.table.doubleAction = @selector(tableDoubleClicked);
    NSScrollView *scroll = [[NSScrollView alloc] init];
    scroll.borderType = NSNoBorder;
    scroll.focusRingType = NSFocusRingTypeNone;
    scroll.hasVerticalScroller = YES;
    scroll.drawsBackground = NO;
    scroll.documentView = self.table;
    self.tableScroll = scroll;
    self.emptyLabel = [NSTextField labelWithString:@""];
    self.emptyLabel.textColor = NSColor.secondaryLabelColor;
    self.openButton = [MRLibraryButton buttonWithTitle:@"打开" symbol:@"arrow.up.forward" target:self action:@selector(open)];
    self.removeButton = [MRLibraryButton buttonWithTitle:@"移除" symbol:@"trash" target:self action:@selector(remove)];
    self.remoteContainer = [self buildRemoteControlPanel];
    self.remoteContainer.hidden = YES;
    for (NSView *v in @[rail, railDivider, libraryTitle, navigation, self.heading, done, scroll, self.remoteContainer, self.emptyLabel, self.openButton, self.removeButton]) {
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
        [self.remoteContainer.topAnchor constraintEqualToAnchor:self.heading.bottomAnchor constant:16],
        [self.remoteContainer.leadingAnchor constraintEqualToAnchor:self.heading.leadingAnchor],
        [self.remoteContainer.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-18],
        [self.remoteContainer.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor constant:-18],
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
    [[NSNotificationCenter defaultCenter] addObserver:self selector:@selector(remotePaired:) name:MRRemoteCastPairedNotification object:nil];
    [self reload];
}

- (NSView *)buildRemoteControlPanel
{
    NSView *card = [[NSView alloc] init];
    card.wantsLayer = YES;
    card.layer.cornerRadius = 12.0;
    card.layer.backgroundColor = [NSColor colorWithWhite:1.0 alpha:0.05].CGColor;
    card.layer.borderWidth = 1.0;
    card.layer.borderColor = [NSColor colorWithWhite:1.0 alpha:0.10].CGColor;

    NSView *qrFrame = [[NSView alloc] init];
    qrFrame.wantsLayer = YES;
    qrFrame.layer.cornerRadius = 10.0;
    qrFrame.layer.backgroundColor = [NSColor whiteColor].CGColor;
    qrFrame.translatesAutoresizingMaskIntoConstraints = NO;
    [card addSubview:qrFrame];

    self.remoteQRView = [[NSImageView alloc] init];
    self.remoteQRView.imageScaling = NSImageScaleProportionallyUpOrDown;
    self.remoteQRView.translatesAutoresizingMaskIntoConstraints = NO;
    [qrFrame addSubview:self.remoteQRView];

    self.remoteDeviceLabel = [NSTextField labelWithString:@""];
    self.remoteDeviceLabel.font = [NSFont systemFontOfSize:16 weight:NSFontWeightBold];
    self.remoteDeviceLabel.textColor = [NSColor whiteColor];
    self.remoteDeviceLabel.lineBreakMode = NSLineBreakByTruncatingTail;

    self.remoteAddrLabel = [NSTextField labelWithString:@""];
    self.remoteAddrLabel.font = [NSFont monospacedSystemFontOfSize:12.5 weight:NSFontWeightMedium];
    self.remoteAddrLabel.textColor = [NSColor colorWithRed:0.25 green:0.78 blue:0.92 alpha:1.0];

    NSTextField *guide = [NSTextField wrappingLabelWithString:
            @"1. 确保手机与本 Mac 连接在同一 Wi-Fi / 局域网\n"
             "2. 打开手机端「影视库」→ 个人中心 → 远程控制\n"
             "3. 点击右上角「扫码」扫描左侧二维码即可完成配对\n"
             "4. 配对后可将手机离线剧集、相册照片/视频与本地音乐直接推送到本 Mac 播放"];
    guide.font = [NSFont systemFontOfSize:12];
    guide.textColor = [NSColor secondaryLabelColor];
    guide.maximumNumberOfLines = 6;

    self.remoteStatusLabel = [NSTextField labelWithString:@"局域网服务已就绪"];
    self.remoteStatusLabel.font = [NSFont systemFontOfSize:11.5 weight:NSFontWeightMedium];
    self.remoteStatusLabel.textColor = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];

    MRLibraryButton *refreshBtn = [MRLibraryButton buttonWithTitle:@"刷新二维码" symbol:@"arrow.clockwise" target:self action:@selector(refreshRemoteQRClicked)];
    refreshBtn.emphasized = YES;
    MRLibraryButton *resetBtn = [MRLibraryButton buttonWithTitle:@"重置配对码" symbol:@"key" target:self action:@selector(resetRemoteTokenClicked)];

    NSStackView *btnRow = [NSStackView stackViewWithViews:@[refreshBtn, resetBtn]];
    btnRow.orientation = NSUserInterfaceLayoutOrientationHorizontal;
    btnRow.spacing = 10;

    for (NSView *v in @[self.remoteDeviceLabel, self.remoteAddrLabel, guide, self.remoteStatusLabel, btnRow]) {
        v.translatesAutoresizingMaskIntoConstraints = NO;
        [card addSubview:v];
    }

    [NSLayoutConstraint activateConstraints:@[
        [qrFrame.leadingAnchor constraintEqualToAnchor:card.leadingAnchor constant:20],
        [qrFrame.centerYAnchor constraintEqualToAnchor:card.centerYAnchor],
        [qrFrame.widthAnchor constraintEqualToConstant:192],
        [qrFrame.heightAnchor constraintEqualToConstant:192],

        [self.remoteQRView.leadingAnchor constraintEqualToAnchor:qrFrame.leadingAnchor constant:8],
        [self.remoteQRView.trailingAnchor constraintEqualToAnchor:qrFrame.trailingAnchor constant:-8],
        [self.remoteQRView.topAnchor constraintEqualToAnchor:qrFrame.topAnchor constant:8],
        [self.remoteQRView.bottomAnchor constraintEqualToAnchor:qrFrame.bottomAnchor constant:-8],

        [self.remoteDeviceLabel.leadingAnchor constraintEqualToAnchor:qrFrame.trailingAnchor constant:22],
        [self.remoteDeviceLabel.trailingAnchor constraintEqualToAnchor:card.trailingAnchor constant:-18],
        [self.remoteDeviceLabel.topAnchor constraintEqualToAnchor:qrFrame.topAnchor constant:4],

        [self.remoteAddrLabel.leadingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.leadingAnchor],
        [self.remoteAddrLabel.trailingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.trailingAnchor],
        [self.remoteAddrLabel.topAnchor constraintEqualToAnchor:self.remoteDeviceLabel.bottomAnchor constant:5],

        [guide.leadingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.leadingAnchor],
        [guide.trailingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.trailingAnchor],
        [guide.topAnchor constraintEqualToAnchor:self.remoteAddrLabel.bottomAnchor constant:12],

        [self.remoteStatusLabel.leadingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.leadingAnchor],
        [self.remoteStatusLabel.trailingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.trailingAnchor],
        [self.remoteStatusLabel.topAnchor constraintEqualToAnchor:guide.bottomAnchor constant:10],

        [btnRow.leadingAnchor constraintEqualToAnchor:self.remoteDeviceLabel.leadingAnchor],
        [btnRow.topAnchor constraintEqualToAnchor:self.remoteStatusLabel.bottomAnchor constant:12],
        [refreshBtn.widthAnchor constraintEqualToConstant:104],
        [refreshBtn.heightAnchor constraintEqualToConstant:28],
        [resetBtn.widthAnchor constraintEqualToConstant:104],
        [resetBtn.heightAnchor constraintEqualToConstant:28],
    ]];

    return card;
}

- (void)refreshRemoteQR
{
    MRRemoteCastServer *srv = [MRRemoteCastServer sharedServer];
    [srv startIfNeeded];
    self.remoteDeviceLabel.stringValue = [srv deviceName];
    if (srv.running) {
        self.remoteAddrLabel.stringValue = [NSString stringWithFormat:@"服务地址：%@:%u",
                                            [srv localIPv4Address], srv.boundPort];
        NSArray<NSString *> *phones = [srv pairedPhoneNames];
        if (phones.count > 0) {
            NSString *joined = [phones componentsJoinedByString:@"、"];
            self.remoteStatusLabel.stringValue = phones.count > 1
                ? [NSString stringWithFormat:@"✓ 已配对设备 (%lu)：%@", (unsigned long)phones.count, joined]
                : [NSString stringWithFormat:@"✓ 已配对设备：%@", joined];
        } else {
            self.remoteStatusLabel.stringValue = @"局域网服务已就绪 · 等待手机扫码";
        }
        self.remoteStatusLabel.textColor = [NSColor colorWithRed:0.20 green:0.82 blue:0.45 alpha:1.0];
        self.remoteQRView.image = [srv pairQRCodeImageWithSize:360.0];
    } else {
        self.remoteAddrLabel.stringValue = @"局域网服务未启动";
        self.remoteStatusLabel.stringValue = @"请检查系统网络/防火墙权限后点击「刷新二维码」";
        self.remoteStatusLabel.textColor = [NSColor colorWithRed:1.0 green:0.42 blue:0.36 alpha:1.0];
        self.remoteQRView.image = nil;
    }
}

- (void)refreshRemoteQRClicked
{
    [self refreshRemoteQR];
}

- (void)resetRemoteTokenClicked
{
    [[MRRemoteCastServer sharedServer] resetPairToken];
    [self refreshRemoteQR];
    self.remoteStatusLabel.stringValue = @"已生成新的配对码，旧手机需重新扫码";
}

- (void)remotePaired:(NSNotification *)note
{
    [self refreshRemoteQR];
}

- (void)systemColorsChanged:(NSNotification *)note
{
    if ([self.section isEqual:MRDownloads]) {
        for (NSUInteger i = 0; i < self.downloadDisplayItems.count; i++) {
            MRDownloadDisplayItem *item = self.downloadDisplayItems[i];
            NSView *view = [self.table viewAtColumn:0 row:(NSInteger)i makeIfNecessary:NO];
            if (item.isAlbum && [view isKindOfClass:[MRDownloadAlbumRowView class]]) {
                [(MRDownloadAlbumRowView *)view applyAlbum:item.album expanded:[self.expandedAlbumKeys containsObject:item.albumKey]];
            } else if (!item.isAlbum && [view isKindOfClass:[MRDownloadRowView class]]) {
                [(MRDownloadRowView *)view applyRecord:item.record albumTitle:item.album.title];
            }
        }
    }
    [self updateActions];
}

- (void)rebuildDownloadDisplayItemsFromRecords:(NSArray<NSDictionary *> *)records
{
    NSArray<MRDownloadAlbumGroup *> *albums = MRGroupDownloadRecordsByAlbum(records);
    self.downloadAlbums = albums;
    NSMutableSet<NSString *> *validKeys = [NSMutableSet setWithCapacity:albums.count];
    for (MRDownloadAlbumGroup *g in albums) [validKeys addObject:g.albumKey];
    [self.expandedAlbumKeys intersectSet:validKeys];

    NSMutableArray<MRDownloadDisplayItem *> *items = [NSMutableArray array];
    for (MRDownloadAlbumGroup *g in albums) {
        MRDownloadDisplayItem *albumItem = [[MRDownloadDisplayItem alloc] init];
        albumItem.isAlbum = YES;
        albumItem.album = g;
        albumItem.albumKey = g.albumKey;
        albumItem.rowKey = [@"album:" stringByAppendingString:g.albumKey];
        [items addObject:albumItem];

        if ([self.expandedAlbumKeys containsObject:g.albumKey]) {
            for (NSDictionary *rec in g.records) {
                MRDownloadDisplayItem *epItem = [[MRDownloadDisplayItem alloc] init];
                epItem.isAlbum = NO;
                epItem.album = g;
                epItem.record = rec;
                epItem.albumKey = g.albumKey;
                NSArray *rid = [rec[@"id"] isKindOfClass:[NSArray class]] ? rec[@"id"] : @[];
                NSMutableArray<NSString *> *parts = [NSMutableArray arrayWithCapacity:rid.count];
                for (id p in rid) [parts addObject:[p description] ?: @""];
                epItem.rowKey = [@"ep:" stringByAppendingString:[parts componentsJoinedByString:@"|"]];
                [items addObject:epItem];
            }
        }
    }
    self.downloadDisplayItems = items;
}

- (void)toggleAlbumExpanded:(NSString *)albumKey
{
    if (!albumKey.length) return;
    if ([self.expandedAlbumKeys containsObject:albumKey]) {
        [self.expandedAlbumKeys removeObject:albumKey];
    } else {
        [self.expandedAlbumKeys addObject:albumKey];
    }
    [self reloadPreservingSelection:YES];
}

- (void)tableRowClicked
{
    if (![self.section isEqual:MRDownloads]) return;
    NSInteger clickedRow = self.table.clickedRow;
    if (clickedRow < 0 || clickedRow >= (NSInteger)self.downloadDisplayItems.count) return;
    MRDownloadDisplayItem *item = self.downloadDisplayItems[clickedRow];
    if (item.isAlbum) {
        [self toggleAlbumExpanded:item.albumKey];
    }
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
    NSUInteger prevDisplayCount = self.downloadDisplayItems.count;
    [self rebuildDownloadDisplayItemsFromRecords:latest];
    if (self.downloadDisplayItems.count != prevDisplayCount) {
        [self reloadPreservingSelection:YES];
        return;
    }

    NSString *updatedAlbumKey = nil;
    for (NSDictionary *rec in latest) {
        if ([rec[@"id"] isEqual:targetId]) {
            updatedAlbumKey = MRDownloadAlbumKeyForRecord(rec);
            break;
        }
    }

    for (NSUInteger i = 0; i < self.downloadDisplayItems.count; i++) {
        MRDownloadDisplayItem *item = self.downloadDisplayItems[i];
        if (item.isAlbum && updatedAlbumKey && [item.albumKey isEqualToString:updatedAlbumKey]) {
            NSView *view = [self.table viewAtColumn:0 row:(NSInteger)i makeIfNecessary:NO];
            if ([view isKindOfClass:[MRDownloadAlbumRowView class]]) {
                [(MRDownloadAlbumRowView *)view applyAlbum:item.album expanded:[self.expandedAlbumKeys containsObject:item.albumKey]];
            }
        } else if (!item.isAlbum && [item.record[@"id"] isEqual:targetId]) {
            NSView *view = [self.table viewAtColumn:0 row:(NSInteger)i makeIfNecessary:NO];
            if ([view isKindOfClass:[MRDownloadRowView class]]) {
                [(MRDownloadRowView *)view applyRecord:item.record albumTitle:item.album.title];
            }
            if ((NSInteger)i == self.table.selectedRow) {
                [self updateActions];
            }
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
    NSString *previousDownloadRowKey = nil;
    if (preserveSelection && self.table.selectedRow >= 0) {
        if ([self.section isEqual:MRDownloads]) {
            if (self.table.selectedRow < (NSInteger)self.downloadDisplayItems.count) {
                previousDownloadRowKey = self.downloadDisplayItems[self.table.selectedRow].rowKey;
            }
        } else if (self.table.selectedRow < (NSInteger)self.rows.count) {
            previousId = self.rows[self.table.selectedRow][@"id"];
        }
    }

    self.heading.stringValue = self.section;
    for (MRLibraryButton *button in self.sectionButtons) button.emphasized = [button.title isEqual:self.section];

    BOOL isRemote = [self.section isEqual:MRRemoteControl];
    self.remoteContainer.hidden = !isRemote;
    self.tableScroll.hidden = isRemote;
    self.openButton.hidden = isRemote;
    self.removeButton.hidden = isRemote;
    if (isRemote) {
        self.emptyLabel.hidden = YES;
        [self refreshRemoteQR];
        return;
    }

    self.rows = [MRLibrary records:self.section];
    if ([self.section isEqual:MRDownloads]) {
        [self rebuildDownloadDisplayItemsFromRecords:self.rows];
    }
    [self.table reloadData];

    if ([self.section isEqual:MRDownloads]) {
        if (previousDownloadRowKey) {
            NSUInteger idx = NSNotFound;
            for (NSUInteger i = 0; i < self.downloadDisplayItems.count; i++) {
                if ([self.downloadDisplayItems[i].rowKey isEqualToString:previousDownloadRowKey]) {
                    idx = i;
                    break;
                }
            }
            if (idx != NSNotFound) {
                [self.table selectRowIndexes:[NSIndexSet indexSetWithIndex:idx] byExtendingSelection:NO];
            } else {
                [self.table deselectAll:nil];
            }
        } else {
            [self.table deselectAll:nil];
        }
    } else if (previousId) {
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

- (NSInteger)numberOfRowsInTableView:(NSTableView *)tableView
{
    if ([self.section isEqual:MRDownloads]) {
        return self.downloadDisplayItems.count;
    }
    return self.rows.count;
}

- (CGFloat)tableView:(NSTableView *)tableView heightOfRow:(NSInteger)row
{
    if ([self.section isEqual:MRDownloads] && row >= 0 && row < (NSInteger)self.downloadDisplayItems.count) {
        return self.downloadDisplayItems[row].isAlbum ? 68.0 : 56.0;
    }
    return 68.0;
}

- (NSView *)tableView:(NSTableView *)tableView viewForTableColumn:(NSTableColumn *)column row:(NSInteger)row
{
    if ([self.section isEqual:MRDownloads]) {
        MRDownloadDisplayItem *item = self.downloadDisplayItems[row];
        __weak typeof(self) weakSelf = self;
        if (item.isAlbum) {
            MRDownloadAlbumRowView *cell = [[MRDownloadAlbumRowView alloc] init];
            [cell applyAlbum:item.album expanded:[self.expandedAlbumKeys containsObject:item.albumKey]];
            [[MRTVBoxSourceManager sharedManager] loadImageWithURLString:item.album.logo completion:^(NSImage *image) {
                cell.poster.image = image;
            }];
            cell.onDeleteAlbum = ^(MRDownloadAlbumGroup *album) {
                for (NSDictionary *rec in [album.records copy]) {
                    [MREpisodeDownload remove:rec];
                }
            };
            return cell;
        }
        NSDictionary *record = item.record;
        MRDownloadRowView *cell = [[MRDownloadRowView alloc] init];
        [cell applyRecord:record albumTitle:item.album.title];
        cell.onPrimaryAction = ^(NSDictionary *rec) {
            [weakSelf performPrimaryDownloadAction:rec];
        };
        cell.onDeleteAction = ^(NSDictionary *rec) {
            [MREpisodeDownload remove:rec];
        };
        return cell;
    }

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
    NSInteger count = [self.section isEqual:MRDownloads]
        ? (NSInteger)self.downloadDisplayItems.count
        : (NSInteger)self.rows.count;
    self.removeButton.enabled = self.openButton.enabled = (row >= 0 && row < count);
    self.openButton.title = @"打开";
    [self.openButton setSymbol:@"arrow.up.forward"];
    self.openButton.accentColor = nil;
    self.openButton.emphasized = YES;

    if (row >= 0 && row < count && [self.section isEqual:MRDownloads]) {
        MRDownloadDisplayItem *item = self.downloadDisplayItems[row];
        self.openButton.enabled = YES;
        if (item.isAlbum) {
            BOOL expanded = [self.expandedAlbumKeys containsObject:item.albumKey];
            self.openButton.title = expanded ? @"收起" : @"展开";
            [self.openButton setSymbol:expanded ? @"chevron.up" : @"chevron.down"];
            self.openButton.accentColor = nil;
            self.openButton.emphasized = YES;
            return;
        }
        NSDictionary *record = item.record;
        MREpisodeDownloadState state = [MREpisodeDownload stateForRecord:record];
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

- (void)tableDoubleClicked
{
    if ([self.section isEqual:MRDownloads]) {
        if (self.table.clickedRow < 0 || self.table.clickedRow >= (NSInteger)self.downloadDisplayItems.count) return;
        MRDownloadDisplayItem *item = self.downloadDisplayItems[self.table.clickedRow];
        if (item.isAlbum) return;
        [self performPrimaryDownloadAction:item.record];
        return;
    }
    [self open];
}

- (void)open
{
    if ([self.section isEqual:MRDownloads]) {
        if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.downloadDisplayItems.count) return;
        MRDownloadDisplayItem *item = self.downloadDisplayItems[self.table.selectedRow];
        if (item.isAlbum) {
            [self toggleAlbumExpanded:item.albumKey];
            return;
        }
        [self performPrimaryDownloadAction:item.record];
        return;
    }
    if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.rows.count) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    [self close];
    if (self.onOpen) self.onOpen(self.section, record);
}

- (void)remove
{
    if ([self.section isEqual:MRDownloads]) {
        if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.downloadDisplayItems.count) return;
        MRDownloadDisplayItem *item = self.downloadDisplayItems[self.table.selectedRow];
        if (item.isAlbum) {
            for (NSDictionary *rec in [item.album.records copy]) {
                [MREpisodeDownload remove:rec];
            }
        } else {
            [MREpisodeDownload remove:item.record];
        }
        return;
    }
    if (self.table.selectedRow < 0 || self.table.selectedRow >= (NSInteger)self.rows.count) return;
    NSDictionary *record = self.rows[self.table.selectedRow];
    [MRLibrary remove:record[@"id"] section:self.section];
}

@end
