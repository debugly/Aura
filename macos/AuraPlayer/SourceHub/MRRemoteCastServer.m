//
//  MRRemoteCastServer.m
//  AuraPlayer
//

#import "MRRemoteCastServer.h"
@import CoreImage;

#import <arpa/inet.h>
#import <ifaddrs.h>
#import <net/if.h>
#import <netinet/in.h>
#import <Security/SecRandom.h>
#import <sys/socket.h>
#import <unistd.h>

NSString *const MRRemoteCastPlaybackNotification = @"MRRemoteCastPlaybackNotification";
NSString *const MRRemoteCastPairedNotification = @"MRRemoteCastPairedNotification";

static NSString *const kPrefDeviceId = @"aura_remote_device_id_v1";
static NSString *const kPrefPairToken = @"aura_remote_pair_token_v1";
static NSString *const kPrefPairedPhones = @"aura_remote_paired_phones_v1";
static const uint16_t kDefaultPort = 8989;
static const uint16_t kPortTries = 15;

// ==================== Helpers ====================

static NSString *MRRandomHex(NSUInteger byteCount)
{
    NSMutableData *data = [NSMutableData dataWithLength:byteCount];
    if (SecRandomCopyBytes(kSecRandomDefault, byteCount, data.mutableBytes) != errSecSuccess) {
        uint8_t *bytes = (uint8_t *)data.mutableBytes;
        for (NSUInteger i = 0; i < byteCount; i++) {
            bytes[i] = (uint8_t)arc4random_uniform(256);
        }
    }
    const uint8_t *bytes = (const uint8_t *)data.bytes;
    NSMutableString *hex = [NSMutableString stringWithCapacity:byteCount * 2];
    for (NSUInteger i = 0; i < byteCount; i++) {
        [hex appendFormat:@"%02x", bytes[i]];
    }
    return hex;
}

static NSString *MRGuessMediaType(NSString *urlOrName)
{
    if (urlOrName.length == 0) return @"video";
    NSString *lower = urlOrName.lowercaseString;
    NSRange q = [lower rangeOfString:@"?"];
    if (q.location != NSNotFound) {
        lower = [lower substringToIndex:q.location];
    }
    for (NSString *ext in @[@".jpg", @".jpeg", @".png", @".webp", @".gif", @".bmp", @".heic", @".heif"]) {
        if ([lower hasSuffix:ext]) return @"image";
    }
    for (NSString *ext in @[@".mp3", @".m4a", @".aac", @".flac", @".wav", @".ogg", @".opus", @".ape", @".wma", @".amr"]) {
        if ([lower hasSuffix:ext]) return @"audio";
    }
    return @"video";
}

static NSString *MRNormalizeMediaType(NSDictionary *item)
{
    NSString *t = [item[@"mediaType"] isKindOfClass:[NSString class]] ? item[@"mediaType"] : @"";
    if ([t isEqualToString:@"video"] || [t isEqualToString:@"audio"] || [t isEqualToString:@"image"]) {
        return t;
    }
    NSString *url = [item[@"url"] isKindOfClass:[NSString class]] ? item[@"url"] : @"";
    return MRGuessMediaType(url);
}

static NSImage *MRRotateImageByDegrees(NSImage *image, NSInteger degrees)
{
    if (!image) return nil;
    NSInteger rot = ((degrees % 360) + 360) % 360;
    if (rot == 0) return image;
    NSSize orig = image.size;
    if (orig.width <= 0 || orig.height <= 0) return image;
    BOOL swap = (rot == 90 || rot == 270);
    NSSize target = swap ? NSMakeSize(orig.height, orig.width) : orig;
    NSImage *out = [[NSImage alloc] initWithSize:target];
    [out lockFocus];
    NSAffineTransform *tx = [NSAffineTransform transform];
    [tx translateXBy:target.width / 2.0 yBy:target.height / 2.0];
    // AppKit positive rotation is counter-clockwise; EXIF/Android rotation is clockwise
    [tx rotateByDegrees:-(CGFloat)rot];
    [tx translateXBy:-orig.width / 2.0 yBy:-orig.height / 2.0];
    [tx concat];
    [image drawAtPoint:NSZeroPoint fromRect:NSZeroRect operation:NSCompositingOperationSourceOver fraction:1.0];
    [out unlockFocus];
    return out;
}

// ==================== Remote Image Viewer Window ====================

@interface MRRemoteImageWindow : NSWindow
@property (nonatomic, copy) void (^onStep)(NSInteger delta);
@property (nonatomic, copy) void (^onToggleSlideshow)(void);
@end

@implementation MRRemoteImageWindow
- (void)keyDown:(NSEvent *)event
{
    switch (event.keyCode) {
        case 123: // Left arrow
            if (self.onStep) self.onStep(-1);
            return;
        case 124: // Right arrow
            if (self.onStep) self.onStep(1);
            return;
        case 49: // Space
            if (self.onToggleSlideshow) self.onToggleSlideshow();
            return;
        case 53: // Escape
            [self close];
            return;
        default:
            [super keyDown:event];
            break;
    }
}
@end

@interface MRRemoteImageViewerController : NSWindowController <NSWindowDelegate>
@property (nonatomic, strong) NSImageView *imageView;
@property (nonatomic, strong) NSProgressIndicator *spinner;
@property (nonatomic, strong) NSTextField *titleLabel;
@property (nonatomic, strong) NSTextField *counterLabel;
@property (nonatomic, strong) NSTextField *errorLabel;
@property (nonatomic, strong) NSButton *prevBtn;
@property (nonatomic, strong) NSButton *nextBtn;
@property (nonatomic, strong) NSButton *playBtn;
@property (nonatomic, copy) NSArray<NSString *> *urls;
@property (nonatomic, copy) NSArray<NSString *> *titles;
@property (nonatomic, copy) NSArray<NSNumber *> *rotations;
@property (nonatomic, copy) NSString *phoneName;
@property (nonatomic, assign) NSInteger currentIndex;
@property (nonatomic, assign) NSInteger loadSeq;
@property (nonatomic, strong) NSCache<NSString *, NSImage *> *cache;
@property (nonatomic, strong) NSTimer *slideshowTimer;
@property (nonatomic, assign) BOOL slideshowOn;
@end

@implementation MRRemoteImageViewerController

+ (instancetype)sharedViewer
{
    static MRRemoteImageViewerController *sViewer;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        sViewer = [[MRRemoteImageViewerController alloc] init];
    });
    return sViewer;
}

- (instancetype)init
{
    NSWindowStyleMask mask = NSWindowStyleMaskTitled | NSWindowStyleMaskClosable
            | NSWindowStyleMaskMiniaturizable | NSWindowStyleMaskResizable | NSWindowStyleMaskFullSizeContentView;
    MRRemoteImageWindow *win = [[MRRemoteImageWindow alloc] initWithContentRect:NSMakeRect(0, 0, 1080, 720)
                                                                      styleMask:mask
                                                                        backing:NSBackingStoreBuffered
                                                                          defer:NO];
    win.releasedWhenClosed = NO;
    win.titleVisibility = NSWindowTitleHidden;
    win.titlebarAppearsTransparent = YES;
    win.backgroundColor = [NSColor blackColor];
    if (@available(macOS 10.14, *)) {
        win.appearance = [NSAppearance appearanceNamed:NSAppearanceNameDarkAqua];
    }
    [win center];

    self = [super initWithWindow:win];
    if (self) {
        _cache = [[NSCache alloc] init];
        _cache.countLimit = 24;
        win.delegate = self;
        __weak typeof(self) weakSelf = self;
        win.onStep = ^(NSInteger delta) {
            [weakSelf stepBy:delta];
        };
        win.onToggleSlideshow = ^{
            [weakSelf toggleSlideshow:nil];
        };
        [self setupUIInWindow:win];
    }
    return self;
}

- (void)setupUIInWindow:(NSWindow *)win
{
    NSView *root = win.contentView;
    root.wantsLayer = YES;
    root.layer.backgroundColor = [NSColor blackColor].CGColor;

    self.imageView = [[NSImageView alloc] init];
    self.imageView.imageScaling = NSImageScaleProportionallyUpOrDown;
    self.imageView.imageAlignment = NSImageAlignCenter;
    self.imageView.translatesAutoresizingMaskIntoConstraints = NO;
    [root addSubview:self.imageView];

    self.spinner = [[NSProgressIndicator alloc] init];
    self.spinner.style = NSProgressIndicatorStyleSpinning;
    self.spinner.controlSize = NSControlSizeRegular;
    self.spinner.displayedWhenStopped = NO;
    self.spinner.translatesAutoresizingMaskIntoConstraints = NO;
    [root addSubview:self.spinner];

    self.errorLabel = [NSTextField labelWithString:@""];
    self.errorLabel.textColor = [NSColor colorWithWhite:0.75 alpha:1.0];
    self.errorLabel.font = [NSFont systemFontOfSize:14 weight:NSFontWeightMedium];
    self.errorLabel.alignment = NSTextAlignmentCenter;
    self.errorLabel.hidden = YES;
    self.errorLabel.translatesAutoresizingMaskIntoConstraints = NO;
    [root addSubview:self.errorLabel];

    // Top bar
    NSView *topBar = [[NSView alloc] init];
    topBar.wantsLayer = YES;
    topBar.layer.backgroundColor = [NSColor colorWithWhite:0.0 alpha:0.55].CGColor;
    topBar.translatesAutoresizingMaskIntoConstraints = NO;
    [root addSubview:topBar];

    self.titleLabel = [NSTextField labelWithString:@""];
    self.titleLabel.textColor = [NSColor whiteColor];
    self.titleLabel.font = [NSFont systemFontOfSize:14 weight:NSFontWeightSemibold];
    self.titleLabel.lineBreakMode = NSLineBreakByTruncatingMiddle;
    self.titleLabel.translatesAutoresizingMaskIntoConstraints = NO;
    [topBar addSubview:self.titleLabel];

    self.counterLabel = [NSTextField labelWithString:@""];
    self.counterLabel.textColor = [NSColor colorWithRed:0.28 green:0.70 blue:1.0 alpha:1.0];
    self.counterLabel.font = [NSFont monospacedDigitSystemFontOfSize:12.5 weight:NSFontWeightSemibold];
    self.counterLabel.translatesAutoresizingMaskIntoConstraints = NO;
    [topBar addSubview:self.counterLabel];

    // Bottom floating controls
    NSStackView *ctrlBar = [[NSStackView alloc] init];
    ctrlBar.orientation = NSUserInterfaceLayoutOrientationHorizontal;
    ctrlBar.spacing = 10;
    ctrlBar.edgeInsets = NSEdgeInsetsMake(6, 14, 6, 14);
    ctrlBar.wantsLayer = YES;
    ctrlBar.layer.cornerRadius = 18;
    ctrlBar.layer.backgroundColor = [NSColor colorWithWhite:0.08 alpha:0.78].CGColor;
    ctrlBar.layer.borderWidth = 1.0;
    ctrlBar.layer.borderColor = [NSColor colorWithWhite:1.0 alpha:0.14].CGColor;
    ctrlBar.translatesAutoresizingMaskIntoConstraints = NO;

    self.prevBtn = [self makeBarButton:@"◀ 上一张" action:@selector(prevClicked:)];
    self.playBtn = [self makeBarButton:@"▶ 幻灯片" action:@selector(toggleSlideshow:)];
    self.nextBtn = [self makeBarButton:@"下一张 ▶" action:@selector(nextClicked:)];
    [ctrlBar addArrangedSubview:self.prevBtn];
    [ctrlBar addArrangedSubview:self.playBtn];
    [ctrlBar addArrangedSubview:self.nextBtn];
    [root addSubview:ctrlBar];

    [NSLayoutConstraint activateConstraints:@[
        [self.imageView.leadingAnchor constraintEqualToAnchor:root.leadingAnchor],
        [self.imageView.trailingAnchor constraintEqualToAnchor:root.trailingAnchor],
        [self.imageView.topAnchor constraintEqualToAnchor:root.topAnchor],
        [self.imageView.bottomAnchor constraintEqualToAnchor:root.bottomAnchor],

        [self.spinner.centerXAnchor constraintEqualToAnchor:root.centerXAnchor],
        [self.spinner.centerYAnchor constraintEqualToAnchor:root.centerYAnchor],

        [self.errorLabel.centerXAnchor constraintEqualToAnchor:root.centerXAnchor],
        [self.errorLabel.centerYAnchor constraintEqualToAnchor:root.centerYAnchor],

        [topBar.leadingAnchor constraintEqualToAnchor:root.leadingAnchor],
        [topBar.trailingAnchor constraintEqualToAnchor:root.trailingAnchor],
        [topBar.topAnchor constraintEqualToAnchor:root.topAnchor],
        [topBar.heightAnchor constraintEqualToConstant:44],

        [self.titleLabel.leadingAnchor constraintEqualToAnchor:topBar.leadingAnchor constant:78],
        [self.titleLabel.trailingAnchor constraintLessThanOrEqualToAnchor:self.counterLabel.leadingAnchor constant:-12],
        [self.titleLabel.centerYAnchor constraintEqualToAnchor:topBar.centerYAnchor],

        [self.counterLabel.trailingAnchor constraintEqualToAnchor:topBar.trailingAnchor constant:-18],
        [self.counterLabel.centerYAnchor constraintEqualToAnchor:topBar.centerYAnchor],

        [ctrlBar.centerXAnchor constraintEqualToAnchor:root.centerXAnchor],
        [ctrlBar.bottomAnchor constraintEqualToAnchor:root.bottomAnchor constant:-20],
    ]];
}

- (NSButton *)makeBarButton:(NSString *)title action:(SEL)action
{
    NSButton *btn = [NSButton buttonWithTitle:title target:self action:action];
    btn.bordered = NO;
    btn.font = [NSFont systemFontOfSize:12.5 weight:NSFontWeightMedium];
    btn.contentTintColor = [NSColor whiteColor];
    return btn;
}

- (void)showImages:(NSArray<NSString *> *)urls
            titles:(NSArray<NSString *> *)titles
         rotations:(NSArray<NSNumber *> *)rotations
        startIndex:(NSInteger)startIndex
         phoneName:(NSString *)phoneName
{
    if (urls.count == 0) return;
    self.urls = urls;
    self.titles = titles;
    self.rotations = rotations;
    self.phoneName = phoneName ?: @"";
    [self.cache removeAllObjects];
    [self stopSlideshow];

    BOOL multi = urls.count > 1;
    self.prevBtn.hidden = !multi;
    self.nextBtn.hidden = !multi;
    self.playBtn.hidden = !multi;

    NSInteger idx = MAX(0, MIN((NSInteger)urls.count - 1, startIndex));
    [self showWindow:nil];
    [self.window makeKeyAndOrderFront:nil];
    [NSApp activateIgnoringOtherApps:YES];
    [self loadIndex:idx];
}

- (void)prevClicked:(id)sender { [self stepBy:-1]; }
- (void)nextClicked:(id)sender { [self stepBy:1]; }

- (void)stepBy:(NSInteger)delta
{
    if (self.urls.count == 0) return;
    NSInteger n = (NSInteger)self.urls.count;
    NSInteger next = ((self.currentIndex + delta) % n + n) % n;
    [self loadIndex:next];
}

- (void)toggleSlideshow:(id)sender
{
    if (self.urls.count < 2) return;
    if (self.slideshowOn) {
        [self stopSlideshow];
    } else {
        self.slideshowOn = YES;
        self.playBtn.title = @"⏸ 暂停";
        self.slideshowTimer = [NSTimer scheduledTimerWithTimeInterval:5.0
                                                               target:self
                                                             selector:@selector(slideshowTick)
                                                             userInfo:nil
                                                              repeats:YES];
    }
}

- (void)stopSlideshow
{
    self.slideshowOn = NO;
    [self.slideshowTimer invalidate];
    self.slideshowTimer = nil;
    self.playBtn.title = @"▶ 幻灯片";
}

- (void)slideshowTick
{
    if (!self.slideshowOn || !self.window.isVisible) {
        [self stopSlideshow];
        return;
    }
    [self stepBy:1];
}

- (void)windowWillClose:(NSNotification *)notification
{
    [self stopSlideshow];
}

- (void)loadIndex:(NSInteger)index
{
    self.currentIndex = index;
    NSString *urlStr = self.urls[index];
    NSString *title = (index < (NSInteger)self.titles.count && self.titles[index].length > 0)
            ? self.titles[index] : urlStr.lastPathComponent;
    self.titleLabel.stringValue = self.phoneName.length > 0
            ? [NSString stringWithFormat:@"%@  ·  来自 %@", title, self.phoneName]
            : title;
    self.counterLabel.stringValue = [NSString stringWithFormat:@"%ld / %lu",
                                     (long)(index + 1), (unsigned long)self.urls.count];
    self.errorLabel.hidden = YES;

    NSImage *cached = [self.cache objectForKey:urlStr];
    NSInteger seq = ++self.loadSeq;
    if (cached) {
        [self.spinner stopAnimation:nil];
        self.imageView.image = cached;
        return;
    }

    [self.spinner startAnimation:nil];
    NSInteger rotation = (index < (NSInteger)self.rotations.count) ? self.rotations[index].integerValue : 0;
    NSURL *url = [NSURL URLWithString:urlStr];
    if (!url) {
        [self.spinner stopAnimation:nil];
        self.errorLabel.stringValue = @"图片地址无效";
        self.errorLabel.hidden = NO;
        return;
    }

    __weak typeof(self) weakSelf = self;
    NSURLSessionDataTask *task = [[NSURLSession sharedSession] dataTaskWithURL:url
                                                             completionHandler:^(NSData *data, NSURLResponse *resp, NSError *err) {
        NSImage *img = (data.length > 0 && !err) ? [[NSImage alloc] initWithData:data] : nil;
        if (img && rotation != 0) {
            img = MRRotateImageByDegrees(img, rotation);
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            __strong typeof(weakSelf) strongSelf = weakSelf;
            if (!strongSelf || seq != strongSelf.loadSeq) return;
            [strongSelf.spinner stopAnimation:nil];
            if (img) {
                [strongSelf.cache setObject:img forKey:urlStr];
                strongSelf.imageView.image = img;
            } else {
                strongSelf.imageView.image = nil;
                strongSelf.errorLabel.stringValue = @"图片加载失败，请确认手机与 Mac 处于同一局域网";
                strongSelf.errorLabel.hidden = NO;
            }
        });
    }];
    [task resume];
}

@end

// ==================== MRRemoteCastServer ====================

@interface MRRemoteCastServer ()
@property (nonatomic, assign) int listenFd;
@property (nonatomic, assign, readwrite) BOOL running;
@property (nonatomic, assign, readwrite) uint16_t boundPort;
@property (nonatomic, strong) dispatch_queue_t acceptQueue;
@property (nonatomic, strong) dispatch_queue_t clientQueue;
@end

@implementation MRRemoteCastServer

+ (instancetype)sharedServer
{
    static MRRemoteCastServer *sInstance;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        sInstance = [[MRRemoteCastServer alloc] init];
    });
    return sInstance;
}

- (instancetype)init
{
    self = [super init];
    if (self) {
        _listenFd = -1;
        _boundPort = kDefaultPort;
        _acceptQueue = dispatch_queue_create("com.debugly.aura.remote.accept", DISPATCH_QUEUE_SERIAL);
        _clientQueue = dispatch_queue_create("com.debugly.aura.remote.client", DISPATCH_QUEUE_CONCURRENT);
    }
    return self;
}

- (NSString *)deviceId
{
    NSUserDefaults *ud = [NSUserDefaults standardUserDefaults];
    NSString *val = [ud stringForKey:kPrefDeviceId];
    if (val.length == 0) {
        val = [[NSUUID UUID].UUIDString stringByReplacingOccurrencesOfString:@"-" withString:@""].lowercaseString;
        [ud setObject:val forKey:kPrefDeviceId];
        [ud synchronize];
    }
    return val;
}

- (NSString *)pairToken
{
    NSUserDefaults *ud = [NSUserDefaults standardUserDefaults];
    NSString *val = [ud stringForKey:kPrefPairToken];
    if (val.length == 0) {
        val = MRRandomHex(16);
        [ud setObject:val forKey:kPrefPairToken];
        [ud synchronize];
    }
    return val;
}

- (NSString *)resetPairToken
{
    NSString *val = MRRandomHex(16);
    NSUserDefaults *ud = [NSUserDefaults standardUserDefaults];
    [ud setObject:val forKey:kPrefPairToken];
    [ud removeObjectForKey:kPrefPairedPhones];
    [ud synchronize];
    return val;
}

- (NSArray<NSString *> *)pairedPhoneNames
{
    NSArray *arr = [[NSUserDefaults standardUserDefaults] arrayForKey:kPrefPairedPhones];
    if (![arr isKindOfClass:[NSArray class]]) return @[];
    NSMutableArray<NSString *> *out = [NSMutableArray array];
    for (id obj in arr) {
        if ([obj isKindOfClass:[NSString class]] && [(NSString *)obj length] > 0) {
            [out addObject:obj];
        }
    }
    return out;
}

- (void)recordPairedPhoneName:(NSString *)phoneName
{
    if (phoneName.length == 0) return;
    NSMutableArray<NSString *> *list = [[self pairedPhoneNames] mutableCopy];
    [list removeObject:phoneName];
    [list insertObject:phoneName atIndex:0];
    NSUserDefaults *ud = [NSUserDefaults standardUserDefaults];
    [ud setObject:list forKey:kPrefPairedPhones];
    [ud synchronize];
}

- (NSString *)deviceName
{
    NSString *name = [[NSHost currentHost] localizedName];
    if (name.length == 0) {
        name = [[NSProcessInfo processInfo] hostName];
    }
    return name.length > 0 ? name : @"Aura Mac";
}

- (NSString *)localIPv4Address
{
    struct ifaddrs *interfaces = NULL;
    NSString *preferred = nil;
    NSString *fallback = nil;
    if (getifaddrs(&interfaces) == 0) {
        for (struct ifaddrs *cur = interfaces; cur != NULL; cur = cur->ifa_next) {
            if (!cur->ifa_addr || cur->ifa_addr->sa_family != AF_INET) continue;
            if (!(cur->ifa_flags & IFF_UP) || (cur->ifa_flags & IFF_LOOPBACK)) continue;
            NSString *ifName = cur->ifa_name ? [NSString stringWithUTF8String:cur->ifa_name] : @"";
            if ([ifName hasPrefix:@"utun"] || [ifName hasPrefix:@"awdl"] || [ifName hasPrefix:@"llw"]
                || [ifName hasPrefix:@"bridge"] || [ifName hasPrefix:@"lo"]) {
                continue;
            }
            char buf[INET_ADDRSTRLEN] = {0};
            struct sockaddr_in *sin = (struct sockaddr_in *)cur->ifa_addr;
            if (!inet_ntop(AF_INET, &sin->sin_addr, buf, sizeof(buf))) continue;
            NSString *ip = [NSString stringWithUTF8String:buf];
            if ([ip hasPrefix:@"169.254."]) continue;
            if ([ifName isEqualToString:@"en0"] || [ifName isEqualToString:@"en1"]) {
                preferred = ip;
                break;
            }
            if ([ifName hasPrefix:@"en"] && !preferred) {
                preferred = ip;
            } else if (!fallback) {
                fallback = ip;
            }
        }
        freeifaddrs(interfaces);
    }
    return preferred ?: (fallback ?: @"127.0.0.1");
}

- (NSString *)pairURLString
{
    NSURLComponents *c = [[NSURLComponents alloc] init];
    c.scheme = @"http";
    c.host = [self localIPv4Address];
    c.port = @(self.boundPort > 0 ? self.boundPort : kDefaultPort);
    c.path = @"/remote/pair";
    c.queryItems = @[
        [NSURLQueryItem queryItemWithName:@"v" value:@"1"],
        [NSURLQueryItem queryItemWithName:@"id" value:[self deviceId]],
        [NSURLQueryItem queryItemWithName:@"token" value:[self pairToken]],
        [NSURLQueryItem queryItemWithName:@"name" value:[self deviceName]],
        [NSURLQueryItem queryItemWithName:@"platform" value:@"macos"],
    ];
    return c.URL.absoluteString ?: @"";
}

- (nullable NSImage *)pairQRCodeImageWithSize:(CGFloat)pixelSize
{
    NSString *payload = [self pairURLString];
    if (payload.length == 0) return nil;
    NSData *data = [payload dataUsingEncoding:NSUTF8StringEncoding];
    CIFilter *filter = [CIFilter filterWithName:@"CIQRCodeGenerator"];
    if (!filter) return nil;
    [filter setValue:data forKey:@"inputMessage"];
    [filter setValue:@"M" forKey:@"inputCorrectionLevel"];
    CIImage *ci = filter.outputImage;
    if (!ci) return nil;

    CGRect extent = CGRectIntegral(ci.extent);
    if (CGRectGetWidth(extent) <= 0 || CGRectGetHeight(extent) <= 0) return nil;
    CGFloat scale = MAX(1.0, floor(pixelSize / CGRectGetWidth(extent)));
    CIImage *scaled = [ci imageByApplyingTransform:CGAffineTransformMakeScale(scale, scale)];
    NSCIImageRep *rep = [NSCIImageRep imageRepWithCIImage:scaled];
    NSSize outSize = NSMakeSize(pixelSize, pixelSize);
    NSImage *image = [[NSImage alloc] initWithSize:outSize];
    [image lockFocus];
    [[NSGraphicsContext currentContext] setImageInterpolation:NSImageInterpolationNone];
    [[NSColor whiteColor] setFill];
    NSRectFill(NSMakeRect(0, 0, outSize.width, outSize.height));
    [rep drawInRect:NSMakeRect(0, 0, outSize.width, outSize.height)];
    [image unlockFocus];
    return image;
}

- (void)startIfNeeded
{
    @synchronized (self) {
        if (self.running && self.listenFd >= 0) return;
        int fd = -1;
        uint16_t bound = 0;
        for (uint16_t port = kDefaultPort; port < kDefaultPort + kPortTries; port++) {
            int s = socket(AF_INET, SOCK_STREAM, 0);
            if (s < 0) continue;
            int yes = 1;
            setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
            struct sockaddr_in addr;
            memset(&addr, 0, sizeof(addr));
            addr.sin_len = sizeof(addr);
            addr.sin_family = AF_INET;
            addr.sin_addr.s_addr = htonl(INADDR_ANY);
            addr.sin_port = htons(port);
            if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) == 0 && listen(s, 16) == 0) {
                fd = s;
                bound = port;
                break;
            }
            close(s);
        }
        if (fd < 0) {
            NSLog(@"[AuraRemote] Failed to bind remote cast server socket");
            return;
        }
        self.listenFd = fd;
        self.boundPort = bound;
        self.running = YES;
        NSLog(@"[AuraRemote] macOS remote cast server listening on port %u", bound);

        __weak typeof(self) weakSelf = self;
        dispatch_async(self.acceptQueue, ^{
            while (YES) {
                __strong typeof(weakSelf) strongSelf = weakSelf;
                if (!strongSelf || !strongSelf.running || strongSelf.listenFd < 0) break;
                struct sockaddr_in cliAddr;
                socklen_t cliLen = sizeof(cliAddr);
                int clientFd = accept(strongSelf.listenFd, (struct sockaddr *)&cliAddr, &cliLen);
                if (clientFd < 0) {
                    if (!strongSelf.running) break;
                    continue;
                }
                dispatch_async(strongSelf.clientQueue, ^{
                    [strongSelf handleClientFd:clientFd];
                });
            }
        });
    }
}

- (void)stop
{
    @synchronized (self) {
        self.running = NO;
        if (self.listenFd >= 0) {
            close(self.listenFd);
            self.listenFd = -1;
        }
    }
}

- (void)handleClientFd:(int)fd
{
    struct timeval tv;
    tv.tv_sec = 10;
    tv.tv_usec = 0;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    @try {
        NSMutableData *buf = [NSMutableData data];
        uint8_t tmp[4096];
        NSRange headerEnd = NSMakeRange(NSNotFound, 0);
        NSData *sep = [@"\r\n\r\n" dataUsingEncoding:NSUTF8StringEncoding];
        while (buf.length < 65536) {
            ssize_t n = recv(fd, tmp, sizeof(tmp), 0);
            if (n <= 0) break;
            [buf appendBytes:tmp length:(NSUInteger)n];
            headerEnd = [buf rangeOfData:sep options:0 range:NSMakeRange(0, buf.length)];
            if (headerEnd.location != NSNotFound) break;
        }
        if (headerEnd.location == NSNotFound) {
            close(fd);
            return;
        }

        NSData *headerData = [buf subdataWithRange:NSMakeRange(0, headerEnd.location)];
        NSString *headerStr = [[NSString alloc] initWithData:headerData encoding:NSUTF8StringEncoding] ?: @"";
        NSArray<NSString *> *lines = [headerStr componentsSeparatedByString:@"\r\n"];
        if (lines.count == 0) {
            close(fd);
            return;
        }
        NSArray<NSString *> *reqParts = [lines[0] componentsSeparatedByString:@" "];
        NSString *method = reqParts.count > 0 ? reqParts[0].uppercaseString : @"GET";
        NSString *path = reqParts.count > 1 ? reqParts[1] : @"/";
        NSRange q = [path rangeOfString:@"?"];
        if (q.location != NSNotFound) path = [path substringToIndex:q.location];

        NSUInteger contentLength = 0;
        for (NSUInteger i = 1; i < lines.count; i++) {
            NSRange colon = [lines[i] rangeOfString:@":"];
            if (colon.location != NSNotFound) {
                NSString *k = [[lines[i] substringToIndex:colon.location] stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]].lowercaseString;
                if ([k isEqualToString:@"content-length"]) {
                    NSString *v = [[lines[i] substringFromIndex:colon.location + 1] stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
                    contentLength = (NSUInteger)MAX(0, v.integerValue);
                }
            }
        }

        NSUInteger bodyStart = headerEnd.location + headerEnd.length;
        NSMutableData *bodyData = [NSMutableData data];
        if (buf.length > bodyStart) {
            [bodyData appendBytes:((const uint8_t *)buf.bytes) + bodyStart length:(buf.length - bodyStart)];
        }
        while (bodyData.length < contentLength && bodyData.length < 4 * 1024 * 1024) {
            ssize_t n = recv(fd, tmp, MIN(sizeof(tmp), contentLength - bodyData.length), 0);
            if (n <= 0) break;
            [bodyData appendBytes:tmp length:(NSUInteger)n];
        }

        if ([method isEqualToString:@"OPTIONS"]) {
            [self sendToFd:fd status:200 contentType:@"text/plain; charset=utf-8" body:@"OK"];
        } else if ([method isEqualToString:@"GET"] && [path isEqualToString:@"/remote/pair"]) {
            [self sendToFd:fd status:200 contentType:@"text/html; charset=utf-8" body:[self pairPageHtml]];
        } else if ([method isEqualToString:@"GET"] && [path isEqualToString:@"/api/remote/info"]) {
            [self sendJsonToFd:fd status:200 object:[self infoDictionary]];
        } else if ([method isEqualToString:@"POST"] && [path isEqualToString:@"/api/remote/pair"]) {
            [self handlePairFd:fd bodyData:bodyData];
        } else if ([method isEqualToString:@"POST"] && [path isEqualToString:@"/api/remote/cast"]) {
            [self handleCastFd:fd bodyData:bodyData];
        } else {
            [self sendJsonToFd:fd status:404 object:@{@"ok": @NO, @"msg": @"Not Found"}];
        }
    } @catch (NSException *ex) {
        [self sendJsonToFd:fd status:400 object:@{@"ok": @NO, @"msg": @"请求处理异常"}];
    } @finally {
        close(fd);
    }
}

- (NSDictionary *)infoDictionary
{
    return @{
        @"ok": @YES,
        @"app": @"aura",
        @"v": @1,
        @"id": [self deviceId],
        @"name": [self deviceName],
        @"platform": @"macos",
    };
}

- (NSDictionary *)parseJsonBody:(NSData *)data
{
    if (data.length == 0) return @{};
    id obj = [NSJSONSerialization JSONObjectWithData:data options:0 error:nil];
    return [obj isKindOfClass:[NSDictionary class]] ? obj : @{};
}

- (BOOL)isValidTokenInReq:(NSDictionary *)req
{
    NSString *tok = [req[@"token"] isKindOfClass:[NSString class]] ? req[@"token"] : @"";
    return tok.length > 0 && [tok isEqualToString:[self pairToken]];
}

- (void)handlePairFd:(int)fd bodyData:(NSData *)bodyData
{
    NSDictionary *req = [self parseJsonBody:bodyData];
    if (![self isValidTokenInReq:req]) {
        [self sendJsonToFd:fd status:403 object:@{@"ok": @NO, @"msg": @"配对码已失效，请在 Mac 上重新打开配对二维码扫码"}];
        return;
    }
    NSString *phoneName = [req[@"phoneName"] isKindOfClass:[NSString class]] && [req[@"phoneName"] length] > 0
            ? req[@"phoneName"] : @"手机";
    [self recordPairedPhoneName:phoneName];
    dispatch_async(dispatch_get_main_queue(), ^{
        [[NSNotificationCenter defaultCenter] postNotificationName:MRRemoteCastPairedNotification
                                                            object:self
                                                          userInfo:@{@"phoneName": phoneName}];
    });
    NSMutableDictionary *resp = [[self infoDictionary] mutableCopy];
    resp[@"msg"] = @"配对成功";
    [self sendJsonToFd:fd status:200 object:resp];
}

- (void)handleCastFd:(int)fd bodyData:(NSData *)bodyData
{
    NSDictionary *req = [self parseJsonBody:bodyData];
    if (![self isValidTokenInReq:req]) {
        [self sendJsonToFd:fd status:403 object:@{@"ok": @NO, @"msg": @"配对已失效，请重新扫码配对"}];
        return;
    }
    NSArray *items = [req[@"items"] isKindOfClass:[NSArray class]] ? req[@"items"] : nil;
    if (items.count == 0) {
        [self sendJsonToFd:fd status:400 object:@{@"ok": @NO, @"msg": @"没有可播放的内容"}];
        return;
    }
    NSInteger reqStart = [req[@"startIndex"] isKindOfClass:[NSNumber class]] ? [req[@"startIndex"] integerValue] : 0;
    reqStart = MAX(0, MIN((NSInteger)items.count - 1, reqStart));
    NSDictionary *firstItem = [items[reqStart] isKindOfClass:[NSDictionary class]] ? items[reqStart] : @{};
    NSString *type = MRNormalizeMediaType(firstItem);
    BOOL isLive = [firstItem[@"isLive"] boolValue];

    NSMutableArray<NSString *> *urls = [NSMutableArray array];
    NSMutableArray<NSString *> *titles = [NSMutableArray array];
    NSMutableArray<NSNumber *> *rotations = [NSMutableArray array];
    NSInteger mappedStart = 0;

    for (NSInteger i = 0; i < (NSInteger)items.count; i++) {
        NSDictionary *it = [items[i] isKindOfClass:[NSDictionary class]] ? items[i] : nil;
        if (!it) continue;
        NSString *url = [it[@"url"] isKindOfClass:[NSString class]]
                ? [it[@"url"] stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]] : @"";
        if (url.length == 0 || ![type isEqualToString:MRNormalizeMediaType(it)]) continue;
        if (i == reqStart) mappedStart = (NSInteger)urls.count;
        [urls addObject:url];
        NSString *title = [it[@"title"] isKindOfClass:[NSString class]] ? it[@"title"] : @"";
        [titles addObject:title];
        NSNumber *rot = [it[@"rotation"] isKindOfClass:[NSNumber class]] ? it[@"rotation"] : @0;
        [rotations addObject:rot];
    }
    if (urls.count == 0) {
        [self sendJsonToFd:fd status:400 object:@{@"ok": @NO, @"msg": @"没有可播放的内容"}];
        return;
    }

    NSString *phoneName = [req[@"phoneName"] isKindOfClass:[NSString class]] && [req[@"phoneName"] length] > 0
            ? req[@"phoneName"] : @"手机";
    [self recordPairedPhoneName:phoneName];

    NSDictionary *payload = @{
        @"type": type,
        @"isLive": @(isLive),
        @"urls": urls,
        @"titles": titles,
        @"rotations": rotations,
        @"startIndex": @(mappedStart),
        @"phoneName": phoneName,
    };
    dispatch_async(dispatch_get_main_queue(), ^{
        [[NSNotificationCenter defaultCenter] postNotificationName:MRRemoteCastPlaybackNotification
                                                            object:self
                                                          userInfo:payload];
    });
    NSString *msg = [type isEqualToString:@"image"] ? @"已在 Mac 上打开图片" : @"已在 Mac 上开始播放";
    [self sendJsonToFd:fd status:200 object:@{@"ok": @YES, @"msg": msg}];
}

- (void)sendJsonToFd:(int)fd status:(int)status object:(NSDictionary *)obj
{
    NSData *jsonData = [NSJSONSerialization dataWithJSONObject:obj options:0 error:nil];
    NSString *body = jsonData ? [[NSString alloc] initWithData:jsonData encoding:NSUTF8StringEncoding] : @"{}";
    [self sendToFd:fd status:status contentType:@"application/json; charset=utf-8" body:body];
}

- (void)sendToFd:(int)fd status:(int)status contentType:(NSString *)contentType body:(NSString *)body
{
    NSData *bodyBytes = [(body ?: @"") dataUsingEncoding:NSUTF8StringEncoding];
    NSString *statusText = (status == 200) ? @"OK" : ((status == 403) ? @"Forbidden" : ((status == 400) ? @"Bad Request" : @"Not Found"));
    NSString *header = [NSString stringWithFormat:
            @"HTTP/1.1 %d %@\r\n"
             "Content-Type: %@\r\n"
             "Content-Length: %lu\r\n"
             "Access-Control-Allow-Origin: *\r\n"
             "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
             "Access-Control-Allow-Headers: Content-Type\r\n"
             "Connection: close\r\n\r\n",
            status, statusText, contentType, (unsigned long)bodyBytes.length];
    NSData *headerBytes = [header dataUsingEncoding:NSUTF8StringEncoding];
    NSMutableData *packet = [NSMutableData dataWithCapacity:headerBytes.length + bodyBytes.length];
    [packet appendData:headerBytes];
    [packet appendData:bodyBytes];

    const uint8_t *ptr = (const uint8_t *)packet.bytes;
    NSUInteger remaining = packet.length;
    while (remaining > 0) {
        ssize_t n = send(fd, ptr, remaining, 0);
        if (n <= 0) break;
        ptr += n;
        remaining -= (NSUInteger)n;
    }
}

- (NSString *)pairPageHtml
{
    NSString *safeName = [[[self deviceName] stringByReplacingOccurrencesOfString:@"&" withString:@"&amp;"]
            stringByReplacingOccurrencesOfString:@"<" withString:@"&lt;"];
    return [NSString stringWithFormat:
            @"<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
             "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
             "<title>Aura 远程控制配对</title>"
             "<style>body{background:#0f1218;color:#f5f7fa;font-family:-apple-system,'PingFang SC',sans-serif;"
             "padding:40px 22px;text-align:center}.card{background:#181d27;border:1px solid #2a3346;"
             "border-radius:14px;padding:22px;max-width:420px;margin:24px auto}b{color:#47b2ff}</style></head>"
             "<body><div class=\"card\"><h1>💻 %@</h1>"
             "<p>这是 Aura 影视库（macOS）的<b>远程控制配对码</b>。</p>"
             "<p>请在手机端打开「影视库」→ <b>个人中心</b> → <b>远程控制</b>，点击右上角扫码完成配对。</p>"
             "</div></body></html>", safeName];
}

+ (void)presentRemoteImages:(NSArray<NSString *> *)urls
                     titles:(NSArray<NSString *> *)titles
                  rotations:(NSArray<NSNumber *> *)rotations
                 startIndex:(NSInteger)startIndex
                  phoneName:(NSString *)phoneName
{
    [[MRRemoteImageViewerController sharedViewer] showImages:urls
                                                      titles:titles
                                                   rotations:rotations
                                                  startIndex:startIndex
                                                   phoneName:phoneName];
}

+ (void)closeRemoteImageViewer
{
    [[MRRemoteImageViewerController sharedViewer] close];
}

@end
