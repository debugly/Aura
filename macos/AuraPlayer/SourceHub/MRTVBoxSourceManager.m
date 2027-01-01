//
//  MRTVBoxSourceManager.m
//  AuraPlayer
//
//  Created by Aura on 2026.
//  Copyright © 2026 FSPlayer Mac. All rights reserved.
//

#import "MRTVBoxSourceManager.h"

static NSString * const kAuraSavedSubscriptionsKey = @"aura_tvbox_subscriptions_v1";
static NSString * const kAuraActiveSubscriptionKey = @"aura_tvbox_active_url_v1";
static NSString * const kAuraActiveSubscriptionsKey = @"aura_tvbox_active_urls_v1";
static NSString * const kAuraActiveSiteKey = @"aura_tvbox_active_site_key_v1";
static NSString * const kAuraLocalFileBookmarksKey = @"aura_tvbox_local_bookmarks_v1";
static NSString * const kAuraTVBoxUserAgent = @"okhttp/3.15";

@interface MRSharePageResolveDelegate : NSObject <NSURLSessionDataDelegate>
- (instancetype)initWithRawURL:(NSString *)rawURL pageURL:(NSURL *)pageURL completion:(void (^)(NSString *resolvedURL))completion;
@end

@interface MRTVBoxSourceManager ()
@property (nonatomic, strong, nullable) MRTVBoxConfig *currentConfig;
@property (nonatomic, strong, nullable) MRTVBoxSite *currentSite;
@property (nonatomic, assign) NSUInteger configLoadToken;
@property (nonatomic, strong) NSURLSession *session;
@property (nonatomic, strong) NSCache<NSString *, NSImage *> *imageCache;
@property (nonatomic, strong) dispatch_queue_t logQueue;
@property (nonatomic, strong) NSDateFormatter *logDateFormatter;
@end

@implementation MRTVBoxSourceManager

+ (instancetype)sharedManager
{
    static MRTVBoxSourceManager *instance = nil;
    static dispatch_once_t onceToken;
    dispatch_once(&onceToken, ^{
        instance = [[MRTVBoxSourceManager alloc] init];
    });
    return instance;
}

+ (NSString *)errorLogFilePath
{
    NSArray<NSString *> *paths = NSSearchPathForDirectoriesInDomains(NSLibraryDirectory, NSUserDomainMask, YES);
    NSString *libraryDir = paths.firstObject ?: NSTemporaryDirectory();
    NSString *logDir = [[libraryDir stringByAppendingPathComponent:@"Logs"] stringByAppendingPathComponent:@"AuraPlayer"];
    [[NSFileManager defaultManager] createDirectoryAtPath:logDir withIntermediateDirectories:YES attributes:nil error:nil];
    return [logDir stringByAppendingPathComponent:@"sourcehub.log"];
}

+ (NSInteger)httpStatusCodeFromResponse:(nullable NSURLResponse *)response
{
    return [response isKindOfClass:[NSHTTPURLResponse class]]
        ? [(NSHTTPURLResponse *)response statusCode]
        : 0;
}

- (instancetype)init
{
    self = [super init];
    if (self) {
        NSURLSessionConfiguration *cfg = [NSURLSessionConfiguration defaultSessionConfiguration];
        cfg.timeoutIntervalForRequest = 15.0;
        cfg.timeoutIntervalForResource = 30.0;
        cfg.HTTPAdditionalHeaders = @{
            @"User-Agent": @"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            @"Accept": @"application/json, text/plain, */*"
        };
        _session = [NSURLSession sessionWithConfiguration:cfg];
        _imageCache = [[NSCache alloc] init];
        _imageCache.countLimit = 240;
        _logQueue = dispatch_queue_create("com.auraplayer.sourcehub.log", DISPATCH_QUEUE_SERIAL);
        _logDateFormatter = [[NSDateFormatter alloc] init];
        _logDateFormatter.locale = [NSLocale localeWithLocaleIdentifier:@"en_US_POSIX"];
        _logDateFormatter.dateFormat = @"yyyy-MM-dd HH:mm:ss.SSS";
    }
    return self;
}

#pragma mark - Error Logging

- (void)logErrorWithCategory:(NSString *)category message:(NSString *)message
{
    if (message.length == 0) return;
    NSString *cat = category.length > 0 ? category : @"General";
    NSLog(@"[AuraSourceHub][%@] %@", cat, message);

    NSDate *now = [NSDate date];
    dispatch_async(self.logQueue, ^{
        NSString *logPath = [MRTVBoxSourceManager errorLogFilePath];
        NSFileManager *fm = [NSFileManager defaultManager];

        // Rotate log file if it exceeds 1 MB
        NSDictionary *attrs = [fm attributesOfItemAtPath:logPath error:nil];
        if ([attrs fileSize] > 1024 * 1024) {
            NSString *backupPath = [logPath stringByAppendingString:@".old"];
            [fm removeItemAtPath:backupPath error:nil];
            [fm moveItemAtPath:logPath toPath:backupPath error:nil];
        }

        NSString *timestamp = [self.logDateFormatter stringFromDate:now];
        NSString *line = [NSString stringWithFormat:@"[%@] [ERROR] [%@] %@\n", timestamp, cat, message];
        NSData *lineData = [line dataUsingEncoding:NSUTF8StringEncoding];
        if (lineData.length == 0) return;

        if (![fm fileExistsAtPath:logPath]) {
            [lineData writeToFile:logPath atomically:YES];
        } else {
            NSFileHandle *handle = [NSFileHandle fileHandleForWritingAtPath:logPath];
            if (handle) {
                @try {
                    [handle seekToEndOfFile];
                    [handle writeData:lineData];
                } @catch (NSException *exception) {
                    NSLog(@"[AuraSourceHub][Log] Failed to append log: %@", exception);
                } @finally {
                    [handle closeFile];
                }
            }
        }
    });
}

#pragma mark - Local Sandbox Bookmark & Cache Management

- (nullable NSString *)sandboxCacheDirectory
{
    NSArray<NSString *> *paths = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, YES);
    NSString *baseDir = paths.firstObject;
    if (baseDir.length == 0) return nil;
    NSString *cacheDir = [baseDir stringByAppendingPathComponent:@"AuraSourceCache"];
    [[NSFileManager defaultManager] createDirectoryAtPath:cacheDir withIntermediateDirectories:YES attributes:nil error:nil];
    return cacheDir;
}

- (nullable NSString *)cachedFilePathForOriginalPath:(NSString *)originalPath
{
    NSString *cacheDir = [self sandboxCacheDirectory];
    if (!cacheDir || originalPath.length == 0) return nil;
    NSString *fileName = [NSString stringWithFormat:@"%lu_%@", (unsigned long)[originalPath hash], [originalPath lastPathComponent]];
    return [cacheDir stringByAppendingPathComponent:fileName];
}

- (void)cacheLocalJSONData:(NSData *)data forOriginalPath:(NSString *)originalPath
{
    if (data.length == 0 || originalPath.length == 0) return;
    NSString *cachePath = [self cachedFilePathForOriginalPath:originalPath];
    if (cachePath) {
        [data writeToFile:cachePath atomically:YES];
    }
}

- (void)registerSecurityScopedBookmarkForFileURL:(NSURL *)fileURL
{
    if (!fileURL.isFileURL) return;
    NSString *path = fileURL.path;
    if (path.length == 0) return;

    NSError *bmError = nil;
    NSData *bookmark = [fileURL bookmarkDataWithOptions:(NSURLBookmarkCreationWithSecurityScope | NSURLBookmarkCreationSecurityScopeAllowOnlyReadAccess)
                         includingResourceValuesForKeys:nil
                                          relativeToURL:nil
                                                  error:&bmError];
    if (bookmark.length > 0) {
        NSDictionary *existing = [[NSUserDefaults standardUserDefaults] dictionaryForKey:kAuraLocalFileBookmarksKey];
        NSMutableDictionary *mut = existing ? [existing mutableCopy] : [NSMutableDictionary dictionary];
        mut[path] = bookmark;
        [[NSUserDefaults standardUserDefaults] setObject:mut forKey:kAuraLocalFileBookmarksKey];
        [[NSUserDefaults standardUserDefaults] synchronize];
    }

    NSData *rawData = [NSData dataWithContentsOfURL:fileURL];
    if (rawData.length > 0) {
        [self cacheLocalJSONData:rawData forOriginalPath:path];
    }
}

- (nullable NSData *)readLocalFileWithSandboxSupport:(NSString *)rawPath error:(NSError * _Nullable * _Nullable)outError
{
    NSURL *initialURL = [rawPath hasPrefix:@"file://"] ? [NSURL URLWithString:rawPath] : [NSURL fileURLWithPath:rawPath];
    NSString *path = initialURL.path ?: rawPath;

    // 1. Try security-scoped bookmark first (persists across app restarts)
    NSDictionary *bookmarks = [[NSUserDefaults standardUserDefaults] dictionaryForKey:kAuraLocalFileBookmarksKey];
    NSData *bookmarkData = [bookmarks isKindOfClass:[NSDictionary class]] ? bookmarks[path] : nil;
    if ([bookmarkData isKindOfClass:[NSData class]] && bookmarkData.length > 0) {
        BOOL isStale = NO;
        NSError *resolveErr = nil;
        NSURL *resolvedURL = [NSURL URLByResolvingBookmarkData:bookmarkData
                                                       options:NSURLBookmarkResolutionWithSecurityScope
                                                 relativeToURL:nil
                                           bookmarkDataIsStale:&isStale
                                                         error:&resolveErr];
        if (resolvedURL) {
            BOOL accessed = [resolvedURL startAccessingSecurityScopedResource];
            NSError *readErr = nil;
            NSData *data = [NSData dataWithContentsOfURL:resolvedURL options:0 error:&readErr];
            if (isStale && data.length > 0) {
                [self registerSecurityScopedBookmarkForFileURL:resolvedURL];
            }
            if (accessed) {
                [resolvedURL stopAccessingSecurityScopedResource];
            }
            if (data.length > 0) {
                [self cacheLocalJSONData:data forOriginalPath:path];
                return data;
            }
        }
    }

    // 2. Try direct file read (succeeds during current NSOpenPanel session or non-sandboxed paths)
    NSError *directErr = nil;
    NSData *directData = [NSData dataWithContentsOfURL:initialURL options:0 error:&directErr];
    if (directData.length > 0) {
        [self registerSecurityScopedBookmarkForFileURL:initialURL];
        return directData;
    }

    // 3. Fallback to sandbox container cache copy (handles restarts if file was previously loaded without a bookmark)
    NSString *cachePath = [self cachedFilePathForOriginalPath:path];
    if (cachePath && [[NSFileManager defaultManager] isReadableFileAtPath:cachePath]) {
        NSData *cachedData = [NSData dataWithContentsOfFile:cachePath];
        if (cachedData.length > 0) {
            return cachedData;
        }
    }

    if (outError) {
        *outError = directErr ?: [NSError errorWithDomain:NSCocoaErrorDomain
                                                     code:NSFileReadNoPermissionError
                                                 userInfo:@{NSLocalizedDescriptionKey: @"沙盒无权直接读取该本地文件，请通过「选择本地 JSON…」授权"}];
    }
    return nil;
}

#pragma mark - Subscriptions Persistence

- (NSArray<NSDictionary<NSString *, NSString *> *> *)savedSubscriptions
{
    NSArray *arr = [[NSUserDefaults standardUserDefaults] arrayForKey:kAuraSavedSubscriptionsKey];
    if ([arr isKindOfClass:[NSArray class]]) {
        return arr;
    }
    return @[];
}

- (nullable NSString *)activeSubscriptionURL
{
    return [[NSUserDefaults standardUserDefaults] stringForKey:kAuraActiveSubscriptionKey];
}

- (NSArray<NSString *> *)activeSubscriptionURLs
{
    NSArray *arr = [[NSUserDefaults standardUserDefaults] arrayForKey:kAuraActiveSubscriptionsKey];
    if ([arr isKindOfClass:[NSArray class]] && arr.count > 0) {
        NSMutableArray<NSString *> *clean = [NSMutableArray array];
        for (id item in arr) {
            if ([item isKindOfClass:[NSString class]] && [(NSString *)item length] > 0) {
                [clean addObject:item];
            }
        }
        if (clean.count > 0) {
            return clean;
        }
    }
    NSString *single = self.activeSubscriptionURL;
    return single.length > 0 ? @[single] : @[];
}

- (void)setActiveSubscriptionURLs:(NSArray<NSString *> *)urls
{
    NSMutableArray<NSString *> *deduped = [NSMutableArray array];
    for (NSString *u in urls) {
        NSString *trimmed = [u stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        if (trimmed.length > 0 && ![deduped containsObject:trimmed]) {
            [deduped addObject:trimmed];
        }
    }
    [[NSUserDefaults standardUserDefaults] setObject:deduped forKey:kAuraActiveSubscriptionsKey];
    if (deduped.lastObject.length > 0) {
        [[NSUserDefaults standardUserDefaults] setObject:deduped.lastObject forKey:kAuraActiveSubscriptionKey];
    } else {
        [[NSUserDefaults standardUserDefaults] removeObjectForKey:kAuraActiveSubscriptionKey];
    }
    [[NSUserDefaults standardUserDefaults] synchronize];
}

- (void)appendActiveSubscriptionURL:(NSString *)url
{
    NSString *trimmed = [url stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmed.length == 0) return;
    NSMutableArray<NSString *> *urls = [self.activeSubscriptionURLs mutableCopy];
    if (![urls containsObject:trimmed]) {
        [urls addObject:trimmed];
    }
    [self setActiveSubscriptionURLs:urls];
}

- (void)saveSubscriptionWithName:(NSString *)name url:(NSString *)url
{
    NSString *trimmedURL = [url stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmedURL.length == 0) return;

    NSString *displayName = [name stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (displayName.length == 0) {
        NSURL *u = [NSURL URLWithString:trimmedURL];
        displayName = u.host.length > 0 ? u.host : [trimmedURL lastPathComponent];
        if (displayName.length == 0) displayName = @"自定义源";
    }

    NSMutableArray *list = [self.savedSubscriptions mutableCopy];
    NSInteger existingIdx = NSNotFound;
    for (NSUInteger i = 0; i < list.count; i++) {
        if ([list[i][@"url"] isEqualToString:trimmedURL]) {
            existingIdx = i;
            break;
        }
    }
    NSDictionary *entry = @{@"name": displayName, @"url": trimmedURL};
    if (existingIdx != NSNotFound) {
        list[existingIdx] = entry;
    } else {
        [list insertObject:entry atIndex:0];
    }

    [[NSUserDefaults standardUserDefaults] setObject:list forKey:kAuraSavedSubscriptionsKey];
    [[NSUserDefaults standardUserDefaults] setObject:trimmedURL forKey:kAuraActiveSubscriptionKey];
    [[NSUserDefaults standardUserDefaults] synchronize];
}

- (void)removeActiveSubscriptionURL:(NSString *)url
{
    NSString *trimmed = [url stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmed.length == 0) return;
    NSMutableArray<NSString *> *urls = [self.activeSubscriptionURLs mutableCopy];
    [urls removeObject:trimmed];
    [self setActiveSubscriptionURLs:urls];
    if (urls.count == 0) {
        self.currentConfig = nil;
        self.currentSite = nil;
    }
}

- (void)clearActiveSubscriptions
{
    [self setActiveSubscriptionURLs:@[]];
    self.currentConfig = nil;
    self.currentSite = nil;
}

- (void)removeSubscriptionWithURL:(NSString *)url
{
    NSMutableArray *list = [self.savedSubscriptions mutableCopy];
    NSPredicate *pred = [NSPredicate predicateWithBlock:^BOOL(NSDictionary *obj, NSDictionary *bindings) {
        return ![obj[@"url"] isEqualToString:url];
    }];
    [list filterUsingPredicate:pred];
    [[NSUserDefaults standardUserDefaults] setObject:list forKey:kAuraSavedSubscriptionsKey];
    if ([self.activeSubscriptionURL isEqualToString:url]) {
        NSString *nextURL = list.count > 0 ? list.firstObject[@"url"] : nil;
        [[NSUserDefaults standardUserDefaults] setObject:nextURL forKey:kAuraActiveSubscriptionKey];
    }
    [[NSUserDefaults standardUserDefaults] synchronize];
}

- (void)selectSite:(MRTVBoxSite *)site
{
    self.currentSite = site;
    if (site.key.length > 0) {
        [[NSUserDefaults standardUserDefaults] setObject:site.key forKey:kAuraActiveSiteKey];
    }
}

#pragma mark - Lenient JSON Preprocessor

+ (NSString *)stripCommentsFromJSONString:(NSString *)input
{
    if (input.length == 0) return input;
    NSMutableString *out = [NSMutableString stringWithCapacity:input.length];
    BOOL inString = NO;
    BOOL escaped = NO;
    NSUInteger len = input.length;
    NSUInteger i = 0;

    while (i < len) {
        unichar c = [input characterAtIndex:i];
        if (inString) {
            [out appendFormat:@"%C", c];
            if (escaped) {
                escaped = NO;
            } else if (c == '\\') {
                escaped = YES;
            } else if (c == '"') {
                inString = NO;
            }
            i++;
            continue;
        }

        if (c == '"') {
            inString = YES;
            [out appendFormat:@"%C", c];
            i++;
            continue;
        }

        if (c == '/' && i + 1 < len && [input characterAtIndex:i + 1] == '/') {
            i += 2;
            while (i < len) {
                unichar nc = [input characterAtIndex:i];
                if (nc == '\n' || nc == '\r') {
                    [out appendFormat:@"%C", nc];
                    i++;
                    break;
                }
                i++;
            }
            continue;
        }

        if (c == '/' && i + 1 < len && [input characterAtIndex:i + 1] == '*') {
            i += 2;
            while (i + 1 < len) {
                if ([input characterAtIndex:i] == '*' && [input characterAtIndex:i + 1] == '/') {
                    i += 2;
                    break;
                }
                i++;
            }
            continue;
        }

        [out appendFormat:@"%C", c];
        i++;
    }
    return out;
}

+ (nullable NSURL *)normalizedRemoteURLFromString:(NSString *)rawString
{
    NSString *candidate = [rawString stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (candidate.length == 0) return nil;
    if (![candidate containsString:@"://"] && ![candidate hasPrefix:@"/"]) {
        candidate = [@"http://" stringByAppendingString:candidate];
    }
    NSURL *url = [NSURL URLWithString:candidate];
    if (!url) {
        NSString *encoded = [candidate stringByAddingPercentEncodingWithAllowedCharacters:[NSCharacterSet URLFragmentAllowedCharacterSet]];
        url = [NSURL URLWithString:encoded];
    }
    return url;
}

+ (nullable id)parseLenientJSONData:(NSData *)data error:(NSError * _Nullable * _Nullable)error
{
    if (data.length == 0) {
        if (error) {
            *error = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-1 userInfo:@{NSLocalizedDescriptionKey: @"返回内容为空"}];
        }
        return nil;
    }

    NSError *fastErr = nil;
    id obj = [NSJSONSerialization JSONObjectWithData:data options:NSJSONReadingAllowFragments error:&fastErr];
    if (obj) {
        return obj;
    }

    NSString *rawStr = [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding];
    if (!rawStr) {
        rawStr = [[NSString alloc] initWithData:data encoding:NSISOLatin1StringEncoding];
    }
    if (!rawStr) {
        if (error) *error = fastErr;
        return nil;
    }

    if ([rawStr hasPrefix:@"\uFEFF"]) {
        rawStr = [rawStr substringFromIndex:1];
    }

    NSError *cleanedErr = nil;
    NSString *cleaned = [self stripCommentsFromJSONString:rawStr];
    NSData *cleanedData = [cleaned dataUsingEncoding:NSUTF8StringEncoding];
    if (cleanedData.length > 0) {
        id cleanedObj = [NSJSONSerialization JSONObjectWithData:cleanedData options:NSJSONReadingAllowFragments error:&cleanedErr];
        if (cleanedObj) {
            return cleanedObj;
        }
    }

    // Scan raw bytes (Latin-1 preserves binary image headers) for "**" + Base64(JSON)
    // so image-wrapped configs larger than 64 bytes decode cleanly.
    NSString *scanStr = [[NSString alloc] initWithData:data encoding:NSISOLatin1StringEncoding] ?: rawStr;
    NSUInteger searchLocation = 0;
    NSUInteger totalLen = scanStr.length;
    while (searchLocation + 2 <= totalLen) {
        NSRange starRange = [scanStr rangeOfString:@"**" options:0 range:NSMakeRange(searchLocation, totalLen - searchLocation)];
        if (starRange.location == NSNotFound) {
            break;
        }
        searchLocation = NSMaxRange(starRange);
        NSString *b64 = [[scanStr substringFromIndex:searchLocation] stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        if (b64.length == 0) {
            continue;
        }
        NSData *decoded = [[NSData alloc] initWithBase64EncodedString:b64 options:NSDataBase64DecodingIgnoreUnknownCharacters];
        if (decoded.length == 0) {
            continue;
        }
        NSString *decodedStr = [[NSString alloc] initWithData:decoded encoding:NSUTF8StringEncoding];
        if (decodedStr.length == 0) {
            continue;
        }
        if ([decodedStr hasPrefix:@"\uFEFF"]) {
            decodedStr = [decodedStr substringFromIndex:1];
        }
        NSData *decodedUTF8 = [decodedStr dataUsingEncoding:NSUTF8StringEncoding];
        if (decodedUTF8.length > 0) {
            id decodedObj = [NSJSONSerialization JSONObjectWithData:decodedUTF8 options:0 error:nil];
            if ([decodedObj isKindOfClass:[NSDictionary class]] || [decodedObj isKindOfClass:[NSArray class]]) {
                return decodedObj;
            }
        }
        NSString *decodedCleaned = [self stripCommentsFromJSONString:decodedStr];
        NSData *decodedCleanedData = [decodedCleaned dataUsingEncoding:NSUTF8StringEncoding];
        if (decodedCleanedData.length > 0) {
            id decodedObj = [NSJSONSerialization JSONObjectWithData:decodedCleanedData options:0 error:nil];
            if ([decodedObj isKindOfClass:[NSDictionary class]] || [decodedObj isKindOfClass:[NSArray class]]) {
                return decodedObj;
            }
        }
    }

    if (error) {
        *error = cleanedErr ?: fastErr;
    }
    return nil;
}

#pragma mark - Config Loading & Aggregation

+ (MRTVBoxConfig *)mergeConfig:(MRTVBoxConfig *)incoming intoConfig:(nullable MRTVBoxConfig *)existing
{
    if (!existing) {
        return incoming;
    }

    MRTVBoxConfig *merged = [[MRTVBoxConfig alloc] init];
    merged.sourceURL = incoming.sourceURL ?: existing.sourceURL;
    merged.title = existing.title.length > 0 ? existing.title : incoming.title;

    // 1. Merge repos (dedupe by url)
    NSMutableArray<MRTVBoxRepoItem *> *repos = [NSMutableArray array];
    NSMutableSet<NSString *> *seenRepoURLs = [NSMutableSet set];
    for (MRTVBoxRepoItem *r in existing.repos) {
        if (r.url.length > 0 && ![seenRepoURLs containsObject:r.url]) {
            [seenRepoURLs addObject:r.url];
            [repos addObject:r];
        }
    }
    for (MRTVBoxRepoItem *r in incoming.repos) {
        if (r.url.length > 0 && ![seenRepoURLs containsObject:r.url]) {
            [seenRepoURLs addObject:r.url];
            [repos addObject:r];
        }
    }
    merged.repos = repos;

    // 2. Merge sites (dedupe by api + name)
    NSMutableArray<MRTVBoxSite *> *sites = [NSMutableArray array];
    NSMutableSet<NSString *> *seenSiteIds = [NSMutableSet set];
    for (MRTVBoxSite *s in existing.sites) {
        NSString *sig = [NSString stringWithFormat:@"%@|%@", s.api ?: @"", s.name ?: @""];
        if (![seenSiteIds containsObject:sig]) {
            [seenSiteIds addObject:sig];
            [sites addObject:s];
        }
    }
    for (MRTVBoxSite *s in incoming.sites) {
        NSString *sig = [NSString stringWithFormat:@"%@|%@", s.api ?: @"", s.name ?: @""];
        if (![seenSiteIds containsObject:sig]) {
            [seenSiteIds addObject:sig];
            [sites addObject:s];
        }
    }
    merged.sites = sites;

    // 3. Merge lives (dedupe by url)
    NSMutableArray<MRTVBoxLiveSource *> *lives = [NSMutableArray array];
    NSMutableSet<NSString *> *seenLiveURLs = [NSMutableSet set];
    for (MRTVBoxLiveSource *l in existing.lives) {
        if (l.url.length > 0 && ![seenLiveURLs containsObject:l.url]) {
            [seenLiveURLs addObject:l.url];
            [lives addObject:l];
        }
    }
    for (MRTVBoxLiveSource *l in incoming.lives) {
        if (l.url.length > 0 && ![seenLiveURLs containsObject:l.url]) {
            [seenLiveURLs addObject:l.url];
            [lives addObject:l];
        }
    }
    merged.lives = lives;

    return merged;
}

- (void)fetchSingleConfigFromURLString:(NSString *)urlString completion:(MRTVBoxConfigCompletion)completion
{
    NSString *trimmed = [urlString stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmed.length == 0) {
        NSError *err = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-2 userInfo:@{NSLocalizedDescriptionKey: @"请输入有效的 JSON 源地址"}];
        if (completion) completion(nil, err);
        return;
    }

    BOOL isLocalFile = ([trimmed hasPrefix:@"/"] || [trimmed hasPrefix:@"file://"]);

    // If user pasted a direct MacCMS endpoint URL, construct a single-site config directly
    if (!isLocalFile && ([trimmed containsString:@"api.php/provide/vod"] || [trimmed containsString:@"/provide/vod"])) {
        NSURL *u = [NSURL URLWithString:trimmed];
        MRTVBoxConfig *config = [[MRTVBoxConfig alloc] init];
        config.sourceURL = trimmed;
        config.title = u.host.length > 0 ? u.host : @"直连采集源";

        MRTVBoxSite *directSite = [[MRTVBoxSite alloc] init];
        directSite.key = trimmed;
        directSite.name = config.title;
        directSite.type = 1;
        directSite.api = trimmed;
        directSite.searchable = YES;
        config.sites = @[directSite];
        config.repos = @[];
        config.lives = @[];

        if (completion) completion(config, nil);
        return;
    }

    void (^handleData)(NSData *, NSURLResponse *, NSError *) = ^(NSData *data, NSURLResponse *response, NSError *netErr) {
        NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
        if (netErr || data.length == 0) {
            [self logErrorWithCategory:@"Config"
                               message:[NSString stringWithFormat:@"Failed to fetch config url=%@ status=%ld bytes=%lu error=%@",
                                        trimmed, (long)statusCode, (unsigned long)data.length, netErr.localizedDescription ?: @"empty response"]];
            if (completion) completion(nil, netErr ?: [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-3 userInfo:@{NSLocalizedDescriptionKey: @"无法获取源内容"}]);
            return;
        }
        if (statusCode >= 400) {
            [self logErrorWithCategory:@"Config"
                               message:[NSString stringWithFormat:@"Config HTTP error url=%@ status=%ld bytes=%lu",
                                        trimmed, (long)statusCode, (unsigned long)data.length]];
        }

        NSError *parseErr = nil;
        id json = [MRTVBoxSourceManager parseLenientJSONData:data error:&parseErr];
        if (![json isKindOfClass:[NSDictionary class]]) {
            [self logErrorWithCategory:@"Config"
                               message:[NSString stringWithFormat:@"Invalid config JSON url=%@ status=%ld bytes=%lu error=%@",
                                        trimmed, (long)statusCode, (unsigned long)data.length, parseErr.localizedDescription ?: @"root is not dictionary"]];
            if (completion) completion(nil, parseErr ?: [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-4 userInfo:@{NSLocalizedDescriptionKey: @"JSON 格式无效"}]);
            return;
        }

        NSDictionary *dict = (NSDictionary *)json;
        MRTVBoxConfig *config = [[MRTVBoxConfig alloc] init];
        config.sourceURL = trimmed;
        NSURL *parsedURL = isLocalFile ? [NSURL fileURLWithPath:trimmed] : [MRTVBoxSourceManager normalizedRemoteURLFromString:trimmed];
        config.title = (!isLocalFile && parsedURL.host.length > 0) ? parsedURL.host : [trimmed lastPathComponent];

        // 1. Multi-repo (影视仓 urls)
        NSArray *rawUrls = dict[@"urls"];
        if ([rawUrls isKindOfClass:[NSArray class]] && rawUrls.count > 0) {
            NSMutableArray<MRTVBoxRepoItem *> *repos = [NSMutableArray array];
            for (id item in rawUrls) {
                if (![item isKindOfClass:[NSDictionary class]]) continue;
                NSString *u = item[@"url"];
                NSString *n = item[@"name"];
                if ([u isKindOfClass:[NSString class]] && u.length > 0) {
                    MRTVBoxRepoItem *repo = [[MRTVBoxRepoItem alloc] init];
                    repo.url = u;
                    repo.name = ([n isKindOfClass:[NSString class]] && n.length > 0) ? n : u;
                    [repos addObject:repo];
                }
            }
            config.repos = repos;
        }

        // 2. Sites (TVBox single-repo)
        NSArray *rawSites = dict[@"sites"];
        NSMutableArray<MRTVBoxSite *> *sites = [NSMutableArray array];
        if ([rawSites isKindOfClass:[NSArray class]]) {
            for (id item in rawSites) {
                if (![item isKindOfClass:[NSDictionary class]]) continue;
                MRTVBoxSite *site = [[MRTVBoxSite alloc] init];
                site.key = [item[@"key"] isKindOfClass:[NSString class]] ? item[@"key"] : @"";
                site.name = [item[@"name"] isKindOfClass:[NSString class]] ? item[@"name"] : site.key;
                site.type = [item[@"type"] respondsToSelector:@selector(integerValue)] ? [item[@"type"] integerValue] : 1;
                site.api = [item[@"api"] isKindOfClass:[NSString class]] ? item[@"api"] : @"";
                site.searchable = [item[@"searchable"] respondsToSelector:@selector(boolValue)] ? [item[@"searchable"] boolValue] : YES;
                if ([item[@"ext"] isKindOfClass:[NSString class]]) {
                    site.ext = item[@"ext"];
                }
                if (site.name.length > 0 && site.api.length > 0) {
                    [sites addObject:site];
                }
            }
        } else if ([dict[@"class"] isKindOfClass:[NSArray class]] || [dict[@"list"] isKindOfClass:[NSArray class]]) {
            MRTVBoxSite *directSite = [[MRTVBoxSite alloc] init];
            directSite.key = trimmed;
            directSite.name = config.title.length > 0 ? config.title : @"直连采集源";
            directSite.type = 1;
            directSite.api = trimmed;
            directSite.searchable = YES;
            [sites addObject:directSite];
        }
        config.sites = sites;

        // 3. Lives
        NSArray *rawLives = dict[@"lives"];
        NSMutableArray<MRTVBoxLiveSource *> *lives = [NSMutableArray array];
        if ([rawLives isKindOfClass:[NSArray class]]) {
            for (id item in rawLives) {
                if (![item isKindOfClass:[NSDictionary class]]) continue;
                NSString *liveURL = [item[@"url"] isKindOfClass:[NSString class]] ? item[@"url"] : nil;
                NSString *liveName = [item[@"name"] isKindOfClass:[NSString class]] ? item[@"name"] : @"直播源";
                if (liveURL.length > 0) {
                    MRTVBoxLiveSource *ls = [[MRTVBoxLiveSource alloc] init];
                    ls.name = liveName;
                    ls.url = liveURL;
                    [lives addObject:ls];
                }
            }
        }
        config.lives = lives;

        if (completion) completion(config, nil);
    };

    if (isLocalFile) {
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
            NSError *readErr = nil;
            NSData *data = [self readLocalFileWithSandboxSupport:trimmed error:&readErr];
            handleData(data, nil, readErr);
        });
    } else {
        NSURL *reqURL = [MRTVBoxSourceManager normalizedRemoteURLFromString:trimmed];
        if (!reqURL) {
            [self logErrorWithCategory:@"Config"
                               message:[NSString stringWithFormat:@"Malformed config URL: %@", trimmed]];
            NSError *err = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-2 userInfo:@{NSLocalizedDescriptionKey: @"URL 格式不正确"}];
            if (completion) completion(nil, err);
            return;
        }
        NSMutableURLRequest *okhttpReq = [NSMutableURLRequest requestWithURL:reqURL];
        [okhttpReq setValue:kAuraTVBoxUserAgent forHTTPHeaderField:@"User-Agent"];
        NSURLSessionDataTask *task = [self.session dataTaskWithRequest:okhttpReq completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
            NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
            id probeJSON = (!error && statusCode < 400 && data.length > 0)
                ? [MRTVBoxSourceManager parseLenientJSONData:data error:nil]
                : nil;
            if ([probeJSON isKindOfClass:[NSDictionary class]]) {
                handleData(data, response, error);
                return;
            }
            // Retry once with the session's default browser User-Agent in case the host rejects okhttp.
            NSURLSessionDataTask *fallbackTask = [self.session dataTaskWithURL:reqURL completionHandler:^(NSData *fbData, NSURLResponse *fbResp, NSError *fbErr) {
                NSInteger fbStatus = [MRTVBoxSourceManager httpStatusCodeFromResponse:fbResp];
                id fbJSON = (!fbErr && fbStatus < 400 && fbData.length > 0)
                    ? [MRTVBoxSourceManager parseLenientJSONData:fbData error:nil]
                    : nil;
                if ([fbJSON isKindOfClass:[NSDictionary class]]) {
                    handleData(fbData, fbResp, fbErr);
                } else if (error || statusCode >= 400 || data.length == 0) {
                    handleData(fbData.length > 0 ? fbData : data, fbResp ?: response, fbErr ?: error);
                } else {
                    handleData(data, response, error);
                }
            }];
            [fallbackTask resume];
        }];
        [task resume];
    }
}

- (MRTVBoxSite *)pickDefaultSiteFromConfig:(MRTVBoxConfig *)config preferIncoming:(nullable MRTVBoxConfig *)incoming existingSite:(nullable MRTVBoxSite *)existingSite
{
    if (incoming) {
        // When appending, prefer the first JSON-supported site from the newly added source so the user sees it right away.
        for (MRTVBoxSite *s in incoming.sites) {
            if (s.isJSONSupported) {
                return s;
            }
        }
        if (existingSite && [config.sites containsObject:existingSite]) {
            return existingSite;
        }
    }

    NSString *lastSiteKey = [[NSUserDefaults standardUserDefaults] stringForKey:kAuraActiveSiteKey];
    for (MRTVBoxSite *s in config.sites) {
        if (lastSiteKey.length > 0 && [s.key isEqualToString:lastSiteKey]) {
            return s;
        }
    }
    for (MRTVBoxSite *s in config.sites) {
        if (s.isJSONSupported) {
            return s;
        }
    }
    return config.sites.firstObject;
}

- (void)loadConfigFromURLString:(NSString *)urlString completion:(MRTVBoxConfigCompletion)completion
{
    [self loadConfigFromURLString:urlString append:NO completion:completion];
}

- (void)loadConfigFromURLString:(NSString *)urlString append:(BOOL)append completion:(MRTVBoxConfigCompletion)completion
{
    NSUInteger token = ++self.configLoadToken;
    NSString *trimmed = [urlString stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    [self fetchSingleConfigFromURLString:trimmed completion:^(MRTVBoxConfig * _Nullable incoming, NSError * _Nullable error) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (self.configLoadToken != token) {
                if (completion) completion(nil, [NSError errorWithDomain:NSURLErrorDomain code:NSURLErrorCancelled userInfo:nil]);
                return;
            }
            if (error || !incoming) {
                if (completion) completion(nil, error);
                return;
            }

            [self saveSubscriptionWithName:incoming.title url:trimmed];

            MRTVBoxConfig *finalConfig = incoming;
            if (append && self.currentConfig != nil) {
                finalConfig = [MRTVBoxSourceManager mergeConfig:incoming intoConfig:self.currentConfig];
                [self appendActiveSubscriptionURL:trimmed];
                self.currentSite = [self pickDefaultSiteFromConfig:finalConfig preferIncoming:incoming existingSite:self.currentSite];
            } else {
                [self setActiveSubscriptionURLs:@[trimmed]];
                self.currentSite = [self pickDefaultSiteFromConfig:finalConfig preferIncoming:nil existingSite:nil];
            }
            self.currentConfig = finalConfig;

            if (completion) completion(finalConfig, nil);
        });
    }];
}

- (void)loadConfigsFromURLStrings:(NSArray<NSString *> *)urlStrings completion:(MRTVBoxConfigCompletion)completion
{
    NSUInteger token = ++self.configLoadToken;
    NSMutableArray<NSString *> *cleanURLs = [NSMutableArray array];
    for (NSString *u in urlStrings) {
        NSString *t = [u stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
        if (t.length > 0 && ![cleanURLs containsObject:t]) {
            [cleanURLs addObject:t];
        }
    }
    if (cleanURLs.count == 0) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (completion) completion(nil, [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-2 userInfo:@{NSLocalizedDescriptionKey: @"暂无已配置的 JSON 源"}]);
        });
        return;
    }

    NSMutableArray *results = [NSMutableArray arrayWithCapacity:cleanURLs.count];
    for (NSUInteger i = 0; i < cleanURLs.count; i++) {
        [results addObject:[NSNull null]];
    }
    __block NSError *lastError = nil;
    dispatch_group_t group = dispatch_group_create();

    for (NSUInteger i = 0; i < cleanURLs.count; i++) {
        dispatch_group_enter(group);
        [self fetchSingleConfigFromURLString:cleanURLs[i] completion:^(MRTVBoxConfig * _Nullable cfg, NSError * _Nullable err) {
            @synchronized (results) {
                if (cfg) {
                    results[i] = cfg;
                } else if (err) {
                    lastError = err;
                }
            }
            dispatch_group_leave(group);
        }];
    }

    dispatch_group_notify(group, dispatch_get_main_queue(), ^{
        if (self.configLoadToken != token) {
            if (completion) completion(nil, [NSError errorWithDomain:NSURLErrorDomain code:NSURLErrorCancelled userInfo:nil]);
            return;
        }
        MRTVBoxConfig *merged = nil;
        for (id item in results) {
            if ([item isKindOfClass:[MRTVBoxConfig class]]) {
                merged = [MRTVBoxSourceManager mergeConfig:(MRTVBoxConfig *)item intoConfig:merged];
            }
        }
        if (!merged) {
            if (completion) completion(nil, lastError ?: [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-3 userInfo:@{NSLocalizedDescriptionKey: @"无法加载已保存的影视源"}]);
            return;
        }
        self.currentConfig = merged;
        self.currentSite = [self pickDefaultSiteFromConfig:merged preferIncoming:nil existingSite:nil];
        if (completion) completion(merged, nil);
    });
}

#pragma mark - CMS API Requests

- (NSURL *)buildAPIURLForSite:(MRTVBoxSite *)site params:(NSDictionary<NSString *, NSString *> *)params
{
    NSString *apiStr = [site.api stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    NSURLComponents *comps = [NSURLComponents componentsWithString:apiStr];
    if (!comps) {
        NSString *encoded = [apiStr stringByAddingPercentEncodingWithAllowedCharacters:[NSCharacterSet URLFragmentAllowedCharacterSet]];
        comps = [NSURLComponents componentsWithString:encoded];
    }
    if (!comps) return nil;
    NSMutableArray<NSURLQueryItem *> *items = [NSMutableArray array];
    for (NSURLQueryItem *item in comps.queryItems) {
        if (!params[item.name]) [items addObject:item];
    }
    for (NSString *k in params) {
        [items addObject:[NSURLQueryItem queryItemWithName:k value:params[k]]];
    }
    comps.queryItems = items;
    return comps.URL;
}

- (void)appendCategoriesFromJSON:(NSDictionary *)json toArray:(NSMutableArray<MRTVBoxCategory *> *)categories
{
    if ([json[@"class"] isKindOfClass:[NSArray class]]) {
        for (id c in json[@"class"]) {
            if (![c isKindOfClass:[NSDictionary class]]) continue;
            MRTVBoxCategory *cat = [[MRTVBoxCategory alloc] init];
            id tid = c[@"type_id"];
            id pid = c[@"type_pid"];
            cat.typeId = [tid isKindOfClass:[NSNumber class]] ? [(NSNumber *)tid stringValue] : ([tid isKindOfClass:[NSString class]] ? tid : @"");
            cat.typePid = [pid isKindOfClass:[NSNumber class]] ? [(NSNumber *)pid stringValue] : ([pid isKindOfClass:[NSString class]] ? pid : @"0");
            cat.typeName = [c[@"type_name"] isKindOfClass:[NSString class]] ? c[@"type_name"] : @"";
            if (cat.typeId.length > 0 && cat.typeName.length > 0) {
                [categories addObject:cat];
            }
        }
    }
}

- (void)fetchHomeForSite:(MRTVBoxSite *)site completion:(MRTVBoxHomeCompletion)completion
{
    if (!site.isJSONSupported) {
        NSError *err = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-10 userInfo:@{NSLocalizedDescriptionKey: @"当前站点为非标准 JSON 源（如 JAR/Spider），请切换到标准 JSON 采集站点"}];
        dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(@[], @[], err); });
        return;
    }

    NSURL *listURL = [self buildAPIURLForSite:site params:@{@"ac": @"list"}];
    NSURL *detailURL = [self buildAPIURLForSite:site params:@{@"ac": @"videolist", @"pg": @"1"}];

    // Fetch ac=list first, then ac=videolist sequentially to avoid anti-CC concurrent rate-limiting on MacCMS servers
    [[self.session dataTaskWithURL:listURL completionHandler:^(NSData *listData, NSURLResponse *listResp, NSError *listError) {
        NSMutableArray<MRTVBoxCategory *> *categories = [NSMutableArray array];
        NSMutableArray<MRTVBoxVodItem *> *fallbackVods = [NSMutableArray array];

        NSInteger listStatus = [MRTVBoxSourceManager httpStatusCodeFromResponse:listResp];
        if (listError || listStatus >= 400 || listData.length == 0) {
            [self logErrorWithCategory:@"API/Home"
                               message:[NSString stringWithFormat:@"ac=list failed site=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", listURL.absoluteString ?: @"", (long)listStatus,
                                        (unsigned long)listData.length, listError.localizedDescription ?: @"empty or HTTP error"]];
        } else {
            NSError *listParseErr = nil;
            id json = [MRTVBoxSourceManager parseLenientJSONData:listData error:&listParseErr];
            if ([json isKindOfClass:[NSDictionary class]]) {
                [self appendCategoriesFromJSON:json toArray:categories];
                if ([json[@"list"] isKindOfClass:[NSArray class]]) {
                    for (id v in json[@"list"]) {
                        if ([v isKindOfClass:[NSDictionary class]]) {
                            [fallbackVods addObject:[MRTVBoxVodItem itemFromDictionary:v siteKey:site.key]];
                        }
                    }
                }
            } else {
                [self logErrorWithCategory:@"API/Home"
                                   message:[NSString stringWithFormat:@"ac=list invalid JSON site=%@ url=%@ status=%ld bytes=%lu error=%@",
                                            site.name ?: site.key ?: @"", listURL.absoluteString ?: @"", (long)listStatus,
                                            (unsigned long)listData.length, listParseErr.localizedDescription ?: @"non-dictionary JSON"]];
            }
        }

        [[self.session dataTaskWithURL:detailURL completionHandler:^(NSData *detailData, NSURLResponse *detailResp, NSError *detailError) {
            NSMutableArray<MRTVBoxVodItem *> *vods = [NSMutableArray array];
            NSInteger detailStatus = [MRTVBoxSourceManager httpStatusCodeFromResponse:detailResp];
            if (detailError || detailStatus >= 400 || detailData.length == 0) {
                [self logErrorWithCategory:@"API/Home"
                                   message:[NSString stringWithFormat:@"ac=videolist failed site=%@ url=%@ status=%ld bytes=%lu error=%@",
                                            site.name ?: site.key ?: @"", detailURL.absoluteString ?: @"", (long)detailStatus,
                                            (unsigned long)detailData.length, detailError.localizedDescription ?: @"empty or HTTP error"]];
            } else {
                NSError *detailParseErr = nil;
                id json = [MRTVBoxSourceManager parseLenientJSONData:detailData error:&detailParseErr];
                if ([json isKindOfClass:[NSDictionary class]]) {
                    if (categories.count == 0) {
                        [self appendCategoriesFromJSON:json toArray:categories];
                    }
                    if ([json[@"list"] isKindOfClass:[NSArray class]]) {
                        for (id v in json[@"list"]) {
                            if ([v isKindOfClass:[NSDictionary class]]) {
                                [vods addObject:[MRTVBoxVodItem itemFromDictionary:v siteKey:site.key]];
                            }
                        }
                    }
                } else {
                    [self logErrorWithCategory:@"API/Home"
                                       message:[NSString stringWithFormat:@"ac=videolist invalid JSON site=%@ url=%@ status=%ld bytes=%lu error=%@",
                                                site.name ?: site.key ?: @"", detailURL.absoluteString ?: @"", (long)detailStatus,
                                                (unsigned long)detailData.length, detailParseErr.localizedDescription ?: @"non-dictionary JSON"]];
                }
            }

            if (vods.count == 0 && fallbackVods.count > 0) {
                vods = fallbackVods;
            }

            // Show leaf categories first because parent categories may have no direct items.
            if (categories.count > 1) {
                NSMutableSet<NSString *> *parentIdsWithChildren = [NSMutableSet set];
                for (MRTVBoxCategory *c in categories) {
                    if (c.typePid.length > 0 && ![c.typePid isEqualToString:@"0"]) {
                        [parentIdsWithChildren addObject:c.typePid];
                    }
                }
                if (parentIdsWithChildren.count > 0 && categories.count > parentIdsWithChildren.count) {
                    NSMutableArray<MRTVBoxCategory *> *leafFirst = [NSMutableArray array];
                    NSMutableArray<MRTVBoxCategory *> *parents = [NSMutableArray array];
                    for (MRTVBoxCategory *c in categories) {
                        if ([parentIdsWithChildren containsObject:c.typeId]) {
                            [parents addObject:c];
                        } else {
                            [leafFirst addObject:c];
                        }
                    }
                    [leafFirst addObjectsFromArray:parents];
                    [categories setArray:leafFirst];
                }
            }

            NSError *finalErr = (categories.count == 0 && vods.count == 0)
                ? (detailError ?: listError ?: [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-11 userInfo:@{NSLocalizedDescriptionKey: @"站点未返回有效的 JSON 影片数据，可尝试切换其他站点"}])
                : nil;

            dispatch_async(dispatch_get_main_queue(), ^{
                if (completion) {
                    completion(categories, vods, finalErr);
                }
            });
        }] resume];
    }] resume];
}

- (void)fetchCategory:(nullable NSString *)typeId site:(MRTVBoxSite *)site page:(NSInteger)page completion:(MRTVBoxVodListCompletion)completion
{
    if (!site.isJSONSupported) {
        NSError *err = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-10 userInfo:@{NSLocalizedDescriptionKey: @"当前站点不支持标准 JSON 采集请求"}];
        dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(@[], 1, err); });
        return;
    }

    NSMutableDictionary *params = [NSMutableDictionary dictionaryWithDictionary:@{
        @"ac": @"videolist",
        @"pg": [NSString stringWithFormat:@"%ld", (long)MAX(1, page)]
    }];
    if (typeId.length > 0) {
        params[@"t"] = typeId;
    }

    NSURL *url = [self buildAPIURLForSite:site params:params];
    if (!url) {
        [self logErrorWithCategory:@"API/Category"
                           message:[NSString stringWithFormat:@"Invalid API URL site=%@ api=%@ typeId=%@ page=%ld",
                                    site.name ?: site.key ?: @"", site.api ?: @"", typeId ?: @"", (long)page]];
        NSError *error = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-2 userInfo:@{NSLocalizedDescriptionKey: @"站点 API 地址无效"}];
        dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(@[], 1, error); });
        return;
    }
    [[self.session dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
        NSError *parseErr = error;
        id json = (!error && data.length > 0) ? [MRTVBoxSourceManager parseLenientJSONData:data error:&parseErr] : nil;
        NSArray *list = [json isKindOfClass:[NSDictionary class]] && [json[@"list"] isKindOfClass:[NSArray class]] ? json[@"list"] : nil;
        if (!list) {
            [self logErrorWithCategory:@"API/Category"
                               message:[NSString stringWithFormat:@"Category request failed site=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", url.absoluteString ?: @"", (long)statusCode,
                                        (unsigned long)data.length, parseErr.localizedDescription ?: @"missing list array"]];
            NSError *responseError = parseErr ?: [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-11 userInfo:@{NSLocalizedDescriptionKey: @"站点未返回有效的频道数据"}];
            dispatch_async(dispatch_get_main_queue(), ^{
                if (completion) completion(@[], 1, responseError);
            });
            return;
        }
        NSMutableArray<MRTVBoxVodItem *> *items = [NSMutableArray array];
        NSInteger pageCount = 1;
        if ([json[@"pagecount"] respondsToSelector:@selector(integerValue)]) {
            pageCount = MAX(1, [json[@"pagecount"] integerValue]);
        }
        for (id v in list) {
            if ([v isKindOfClass:[NSDictionary class]]) {
                MRTVBoxVodItem *item = [MRTVBoxVodItem itemFromDictionary:v siteKey:site.key];
                if (typeId.length == 0 || item.typeId.length == 0 || [item.typeId isEqualToString:typeId]) {
                    [items addObject:item];
                }
            }
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            if (completion) completion(items, pageCount, nil);
        });
    }] resume];
}

- (void)searchKeyword:(NSString *)keyword site:(MRTVBoxSite *)site page:(NSInteger)page completion:(MRTVBoxVodListCompletion)completion
{
    if (!site.isJSONSupported) {
        NSError *err = [NSError errorWithDomain:@"MRTVBoxSourceManager" code:-10 userInfo:@{NSLocalizedDescriptionKey: @"当前站点不支持标准 JSON 搜索"}];
        dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(@[], 1, err); });
        return;
    }

    NSURL *url = [self buildAPIURLForSite:site params:@{
        @"ac": @"videolist",
        @"wd": keyword ?: @"",
        @"pg": [NSString stringWithFormat:@"%ld", (long)MAX(1, page)]
    }];
    [[self.session dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
        if (error || data.length == 0) {
            [self logErrorWithCategory:@"API/Search"
                               message:[NSString stringWithFormat:@"Search request failed site=%@ kw=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", keyword ?: @"", url.absoluteString ?: @"", (long)statusCode,
                                        (unsigned long)data.length, error.localizedDescription ?: @"empty response"]];
            dispatch_async(dispatch_get_main_queue(), ^{
                if (completion) completion(@[], 1, error);
            });
            return;
        }
        NSError *parseErr = nil;
        id json = [MRTVBoxSourceManager parseLenientJSONData:data error:&parseErr];
        if (parseErr || ![json isKindOfClass:[NSDictionary class]]) {
            [self logErrorWithCategory:@"API/Search"
                               message:[NSString stringWithFormat:@"Search JSON parse failed site=%@ kw=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", keyword ?: @"", url.absoluteString ?: @"", (long)statusCode,
                                        (unsigned long)data.length, parseErr.localizedDescription ?: @"non-dictionary JSON"]];
        }
        NSMutableArray<MRTVBoxVodItem *> *items = [NSMutableArray array];
        NSInteger pageCount = 1;
        if ([json isKindOfClass:[NSDictionary class]]) {
            if ([json[@"pagecount"] respondsToSelector:@selector(integerValue)]) {
                pageCount = MAX(1, [json[@"pagecount"] integerValue]);
            }
            if ([json[@"list"] isKindOfClass:[NSArray class]]) {
                NSString *apiPathLower = [NSURL URLWithString:site.api ?: @""].path.lowercaseString ?: site.api.lowercaseString;
                BOOL isStaticJson = [apiPathLower hasSuffix:@".json"];
                NSString *kwTrimmed = [keyword stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
                for (id v in json[@"list"]) {
                    if ([v isKindOfClass:[NSDictionary class]]) {
                        MRTVBoxVodItem *item = [MRTVBoxVodItem itemFromDictionary:v siteKey:site.key];
                        if (!isStaticJson || kwTrimmed.length == 0 ||
                            [item.vodName localizedCaseInsensitiveContainsString:kwTrimmed] ||
                            [item.typeName localizedCaseInsensitiveContainsString:kwTrimmed]) {
                            [items addObject:item];
                        }
                    }
                }
            }
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            if (completion) completion(items, pageCount, parseErr);
        });
    }] resume];
}

- (void)fetchDetailForVodId:(NSString *)vodId site:(MRTVBoxSite *)site completion:(MRTVBoxVodDetailCompletion)completion
{
    if (!site.isJSONSupported || vodId.length == 0) {
        dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(nil, nil); });
        return;
    }

    NSURL *url = [self buildAPIURLForSite:site params:@{
        @"ac": @"videolist",
        @"ids": vodId
    }];
    [[self.session dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
        if (error || data.length == 0) {
            [self logErrorWithCategory:@"API/Detail"
                               message:[NSString stringWithFormat:@"Detail request failed site=%@ vodId=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", vodId, url.absoluteString ?: @"", (long)statusCode,
                                        (unsigned long)data.length, error.localizedDescription ?: @"empty response"]];
            dispatch_async(dispatch_get_main_queue(), ^{ if (completion) completion(nil, error); });
            return;
        }
        NSError *parseErr = nil;
        id json = [MRTVBoxSourceManager parseLenientJSONData:data error:&parseErr];
        MRTVBoxVodItem *detail = nil;
        if ([json isKindOfClass:[NSDictionary class]] && [json[@"list"] isKindOfClass:[NSArray class]]) {
            NSArray *list = (NSArray *)json[@"list"];
            for (id entry in list) {
                if ([entry isKindOfClass:[NSDictionary class]]) {
                    MRTVBoxVodItem *candidate = [MRTVBoxVodItem itemFromDictionary:entry siteKey:site.key];
                    if ([candidate.vodId isEqualToString:vodId]) {
                        detail = candidate;
                        break;
                    }
                }
            }
            if (!detail) {
                id first = [list firstObject];
                if ([first isKindOfClass:[NSDictionary class]]) {
                    detail = [MRTVBoxVodItem itemFromDictionary:first siteKey:site.key];
                }
            }
        }
        if (!detail) {
            [self logErrorWithCategory:@"API/Detail"
                               message:[NSString stringWithFormat:@"Detail parse returned empty site=%@ vodId=%@ url=%@ status=%ld bytes=%lu error=%@",
                                        site.name ?: site.key ?: @"", vodId, url.absoluteString ?: @"", (long)statusCode,
                                        (unsigned long)data.length, parseErr.localizedDescription ?: @"missing list[0]"]];
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            if (completion) completion(detail, nil);
        });
    }] resume];
}

#pragma mark - Poster Image Cache

+ (nullable NSString *)defaultRefererForImageURL:(NSURL *)url
{
    NSString *host = url.host.lowercaseString;
    if (host.length == 0) {
        return nil;
    }
    if ([host hasSuffix:@"doubanio.com"] || [host hasSuffix:@"douban.com"]) {
        return @"https://movie.douban.com/";
    }
    if ([host hasSuffix:@"hdslb.com"] || [host hasSuffix:@"biliimg.com"]) {
        return @"https://www.bilibili.com/";
    }
    if ([host hasSuffix:@"sinaimg.cn"]) {
        return @"https://weibo.com/";
    }
    if ([host hasSuffix:@"qpic.cn"] || [host hasSuffix:@"gtimg.com"]) {
        return @"https://v.qq.com/";
    }
    if ([host hasSuffix:@"iqiyipic.com"] || [host hasSuffix:@"qiyipic.com"]) {
        return @"https://www.iqiyi.com/";
    }
    if ([host hasSuffix:@"ykimg.com"]) {
        return @"https://www.youku.com/";
    }
    if ([host hasSuffix:@"mgtv.com"] || [host hasSuffix:@"hitv.com"]) {
        return @"https://www.mgtv.com/";
    }
    return nil;
}

+ (nullable NSURL *)normalizedImageURLFromString:(NSString *)urlString
{
    NSString *trimmed = [urlString stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceAndNewlineCharacterSet]];
    if (trimmed.length == 0) {
        return nil;
    }
    if ([trimmed hasPrefix:@"//"]) {
        trimmed = [@"https:" stringByAppendingString:trimmed];
    }
    NSURL *url = [NSURL URLWithString:trimmed];
    if (!url) {
        NSString *encoded = [trimmed stringByAddingPercentEncodingWithAllowedCharacters:[NSCharacterSet URLFragmentAllowedCharacterSet]];
        if (encoded.length > 0) {
            url = [NSURL URLWithString:encoded];
        }
    }
    return url;
}

- (void)loadImageWithURLString:(nullable NSString *)urlString completion:(MRTVBoxImageCompletion)completion
{
    if (urlString.length == 0) {
        if (completion) completion(nil);
        return;
    }
    NSImage *cached = [self.imageCache objectForKey:urlString];
    if (cached) {
        if (completion) completion(cached);
        return;
    }
    NSURL *url = [MRTVBoxSourceManager normalizedImageURLFromString:urlString];
    if (!url) {
        [self logErrorWithCategory:@"Poster"
                           message:[NSString stringWithFormat:@"Invalid poster URL: %@", urlString]];
        if (completion) completion(nil);
        return;
    }
    NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:url];
    [request setValue:@"image/avif,image/webp,image/apng,image/*,*/*;q=0.8" forHTTPHeaderField:@"Accept"];
    NSString *referer = [MRTVBoxSourceManager defaultRefererForImageURL:url];
    if (referer.length > 0) {
        [request setValue:referer forHTTPHeaderField:@"Referer"];
    }
    [[self.session dataTaskWithRequest:request completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSImage *img = nil;
        NSInteger statusCode = [MRTVBoxSourceManager httpStatusCodeFromResponse:response];
        NSString *mimeType = response.MIMEType ?: @"";
        if (error) {
            [self logErrorWithCategory:@"Poster"
                               message:[NSString stringWithFormat:@"Poster download failed url=%@ referer=%@ error=%@",
                                        url.absoluteString ?: urlString, referer ?: @"(none)", error.localizedDescription ?: @""]];
        } else if (statusCode >= 400 || (statusCode > 0 && statusCode < 200)) {
            [self logErrorWithCategory:@"Poster"
                               message:[NSString stringWithFormat:@"Poster HTTP error url=%@ status=%ld mime=%@ referer=%@ bytes=%lu",
                                        url.absoluteString ?: urlString, (long)statusCode, mimeType,
                                        referer ?: @"(none)", (unsigned long)data.length]];
        } else if (data.length == 0) {
            [self logErrorWithCategory:@"Poster"
                               message:[NSString stringWithFormat:@"Poster empty body url=%@ status=%ld mime=%@ referer=%@",
                                        url.absoluteString ?: urlString, (long)statusCode, mimeType, referer ?: @"(none)"]];
        } else {
            NSImage *decoded = [[NSImage alloc] initWithData:data];
            if (decoded && decoded.size.width > 0 && decoded.size.height > 0) {
                img = decoded;
                [self.imageCache setObject:img forKey:urlString];
            } else {
                [self logErrorWithCategory:@"Poster"
                                   message:[NSString stringWithFormat:@"Poster decode failed url=%@ status=%ld mime=%@ bytes=%lu",
                                            url.absoluteString ?: urlString, (long)statusCode, mimeType, (unsigned long)data.length]];
            }
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            if (completion) completion(img);
        });
    }] resume];
}

#pragma mark - Web Share Page M3U8 Resolver

+ (BOOL)isDirectMediaStreamURL:(NSString *)urlString
{
    NSString *lower = urlString.lowercaseString;
    for (NSString *ext in @[@".m3u8", @".mp4", @".flv", @".mkv", @".ts", @".mov", @"rtmp://", @"rtsp://", @"rtp://", @"udp://", @"mms://", @"/rtp/", @"/udp/"]) {
        if ([lower containsString:ext]) {
            return YES;
        }
    }
    return NO;
}

- (void)resolvePlayableURL:(NSString *)rawURL completion:(void (^)(NSString *resolvedURL))completion
{
    if (rawURL.length == 0 || [NSURL URLWithString:rawURL].isFileURL || [MRTVBoxSourceManager isDirectMediaStreamURL:rawURL]) {
        if (completion) completion(rawURL);
        return;
    }

    NSURL *pageURL = [NSURL URLWithString:rawURL];
    if (!pageURL) {
        if (completion) completion(rawURL);
        return;
    }

    NSURLSessionConfiguration *cfg = [NSURLSessionConfiguration ephemeralSessionConfiguration];
    cfg.timeoutIntervalForRequest = 8.0;
    cfg.timeoutIntervalForResource = 10.0;
    cfg.HTTPAdditionalHeaders = self.session.configuration.HTTPAdditionalHeaders;

    MRSharePageResolveDelegate *delegate = [[MRSharePageResolveDelegate alloc] initWithRawURL:rawURL pageURL:pageURL completion:completion];
    NSURLSession *probeSession = [NSURLSession sessionWithConfiguration:cfg delegate:delegate delegateQueue:nil];
    NSURLSessionDataTask *task = [probeSession dataTaskWithURL:pageURL];
    [task resume];
}

@end

static const NSUInteger kMRMaxSharePageBytes = 512 * 1024;

@interface MRSharePageResolveDelegate ()
@property (nonatomic, copy) NSString *rawURL;
@property (nonatomic, strong) NSURL *pageURL;
@property (nonatomic, strong) NSMutableData *buffer;
@property (nonatomic, assign) BOOL finished;
@property (nonatomic, copy, nullable) void (^completion)(NSString *resolvedURL);
@end

@implementation MRSharePageResolveDelegate

- (instancetype)initWithRawURL:(NSString *)rawURL pageURL:(NSURL *)pageURL completion:(void (^)(NSString *resolvedURL))completion
{
    self = [super init];
    if (self) {
        _rawURL = [rawURL copy];
        _pageURL = pageURL;
        _buffer = [NSMutableData data];
        _completion = [completion copy];
    }
    return self;
}

+ (BOOL)isHTMLOrTextResponse:(NSURLResponse *)response
{
    NSString *mime = response.MIMEType.lowercaseString;
    if (mime.length == 0 && [response isKindOfClass:[NSHTTPURLResponse class]]) {
        NSString *ct = [[(NSHTTPURLResponse *)response allHeaderFields][@"Content-Type"] lowercaseString];
        if (ct.length > 0) {
            mime = [[ct componentsSeparatedByString:@";"].firstObject stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
        }
    }
    // Only scrape HTML/text responses; cancel immediately for video/*, audio/*, application/octet-stream, etc.
    if ([mime isEqualToString:@"text/html"] ||
        [mime isEqualToString:@"application/xhtml+xml"] ||
        [mime isEqualToString:@"text/plain"]) {
        return YES;
    }
    return NO;
}

- (nullable NSString *)extractM3U8FromBuffer
{
    if (self.buffer.length == 0) return nil;
    NSString *html = [[NSString alloc] initWithData:self.buffer encoding:NSUTF8StringEncoding];
    if (html.length == 0) return nil;

    html = [html stringByReplacingOccurrencesOfString:@"\\/" withString:@"/"];
    NSArray<NSString *> *patterns = @[
        @"var\\s+main\\s*=\\s*[\"']([^\"']+\\.m3u8[^\"']*)[\"']",
        @"[\"']((?:https?://|/)[^\"'\\s]+\\.m3u8[^\"'\\s]*)[\"']"
    ];
    for (NSString *pat in patterns) {
        NSRegularExpression *re = [NSRegularExpression regularExpressionWithPattern:pat options:NSRegularExpressionCaseInsensitive error:nil];
        NSTextCheckingResult *match = [re firstMatchInString:html options:0 range:NSMakeRange(0, html.length)];
        if (match && match.numberOfRanges > 1) {
            NSString *candidate = [html substringWithRange:[match rangeAtIndex:1]];
            if ([candidate hasPrefix:@"http://"] || [candidate hasPrefix:@"https://"]) {
                return candidate;
            } else if ([candidate hasPrefix:@"/"]) {
                NSURL *resolved = [NSURL URLWithString:candidate relativeToURL:self.pageURL];
                if (resolved.absoluteString.length > 0) {
                    return resolved.absoluteString;
                }
            }
        }
    }
    return nil;
}

- (void)finishWithURL:(NSString *)url session:(NSURLSession *)session
{
    if (self.finished) return;
    self.finished = YES;
    void (^cb)(NSString *) = self.completion;
    self.completion = nil;
    [session invalidateAndCancel];
    if (cb) {
        dispatch_async(dispatch_get_main_queue(), ^{
            cb(url.length > 0 ? url : self.rawURL);
        });
    }
}

- (void)URLSession:(NSURLSession *)session
          dataTask:(NSURLSessionDataTask *)dataTask
didReceiveResponse:(NSURLResponse *)response
 completionHandler:(void (^)(NSURLSessionResponseDisposition))completionHandler
{
    if (![MRSharePageResolveDelegate isHTMLOrTextResponse:response]) {
        completionHandler(NSURLSessionResponseCancel);
        [self finishWithURL:self.rawURL session:session];
        return;
    }
    completionHandler(NSURLSessionResponseAllow);
}

- (void)URLSession:(NSURLSession *)session
          dataTask:(NSURLSessionDataTask *)dataTask
    didReceiveData:(NSData *)data
{
    if (self.finished) return;
    [self.buffer appendData:data];
    if (self.buffer.length >= kMRMaxSharePageBytes) {
        NSString *extracted = [self extractM3U8FromBuffer];
        [self finishWithURL:(extracted ?: self.rawURL) session:session];
    }
}

- (void)URLSession:(NSURLSession *)session
              task:(NSURLSessionTask *)task
didCompleteWithError:(nullable NSError *)error
{
    if (error && !([error.domain isEqualToString:NSURLErrorDomain] && error.code == NSURLErrorCancelled)) {
        [[MRTVBoxSourceManager sharedManager] logErrorWithCategory:@"Resolve"
                                                           message:[NSString stringWithFormat:@"Share page resolve failed url=%@ error=%@",
                                                                    self.rawURL ?: @"", error.localizedDescription ?: @""]];
    }
    if (self.finished) return;
    NSString *extracted = (!error && self.buffer.length > 0) ? [self extractM3U8FromBuffer] : nil;
    [self finishWithURL:(extracted ?: self.rawURL) session:session];
}

@end
