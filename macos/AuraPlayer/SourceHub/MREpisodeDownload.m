#import "MREpisodeDownload.h"
#import "MRLibrary.h"
#import "MRTVBoxSourceManager.h"
#import <CommonCrypto/CommonDigest.h>

NSString *const MRDownloads = @"离线下载";
NSString *const MREpisodeDownloadProgressNotification = @"MREpisodeDownloadProgressNotification";

static const NSInteger kRequestMaxRetries = 3;
static const NSInteger kDirectMaxRetries = 3;
static const NSInteger kTaskMaxAutoRetries = 2;

static NSString *MRShortSHA256(NSString *input)
{
    NSData *data = [input ?: @"" dataUsingEncoding:NSUTF8StringEncoding];
    unsigned char digest[CC_SHA256_DIGEST_LENGTH];
    CC_SHA256(data.bytes, (CC_LONG)data.length, digest);
    NSMutableString *hex = [NSMutableString stringWithCapacity:16];
    for (int i = 0; i < 8; i++) {
        [hex appendFormat:@"%02x", digest[i]];
    }
    return hex;
}

static BOOL MRIsNonRetryableStatus(NSInteger statusCode)
{
    return statusCode == 404 || statusCode == 410;
}

static BOOL MRIsLikelyHlsURL(NSURL *url)
{
    NSString *path = url.path.lowercaseString ?: @"";
    NSString *abs = url.absoluteString.lowercaseString ?: @"";
    return [path hasSuffix:@".m3u8"] || [abs containsString:@".m3u8?"];
}

// Helper delegate for streaming direct media downloads with Range resume & real-time progress.
@interface MRDirectStreamRunner : NSObject <NSURLSessionDataDelegate>
@property (nonatomic, strong) NSURL *partURL;
@property (nonatomic) long long existingBytes;
@property (nonatomic, copy) BOOL (^shouldCancel)(void);
@property (nonatomic, copy) void (^onProgress)(long long downloaded, long long total);

@property (nonatomic, strong) NSFileHandle *fileHandle;
@property (nonatomic) long long downloadedBytes;
@property (nonatomic) long long totalBytes;
@property (nonatomic) NSInteger httpStatusCode;
@property (nonatomic, copy) NSString *mimeType;
@property (nonatomic, strong) NSURL *finalURL;
@property (nonatomic, strong) NSError *error;
@property (nonatomic, strong) dispatch_semaphore_t doneSemaphore;
@property (nonatomic) CFAbsoluteTime lastProgressEmit;
@property (nonatomic) BOOL isHlsResponse;
@property (nonatomic, strong) NSMutableData *hlsProbeBuffer;
@end

@implementation MRDirectStreamRunner

- (void)runWithSession:(NSURLSession *)session url:(NSURL *)url
{
    self.doneSemaphore = dispatch_semaphore_create(0);
    self.downloadedBytes = 0;
    self.totalBytes = 0;
    self.httpStatusCode = 0;
    self.error = nil;
    self.isHlsResponse = NO;
    self.hlsProbeBuffer = nil;

    NSMutableURLRequest *req = [NSMutableURLRequest requestWithURL:url
                                                       cachePolicy:NSURLRequestReloadIgnoringLocalCacheData
                                                   timeoutInterval:30.0];
    if (self.existingBytes > 0) {
        [req setValue:[NSString stringWithFormat:@"bytes=%lld-", self.existingBytes] forHTTPHeaderField:@"Range"];
    }
    NSURLSessionDataTask *task = [session dataTaskWithRequest:req];
    [task resume];
    dispatch_semaphore_wait(self.doneSemaphore, DISPATCH_TIME_FOREVER);
    [self closeHandle];
}

- (void)closeHandle
{
    if (self.fileHandle) {
        @try { [self.fileHandle synchronizeFile]; } @catch (NSException *ignored) {}
        @try { [self.fileHandle closeFile]; } @catch (NSException *ignored) {}
        self.fileHandle = nil;
    }
}

- (void)URLSession:(NSURLSession *)session
          dataTask:(NSURLSessionDataTask *)dataTask
didReceiveResponse:(NSURLResponse *)response
 completionHandler:(void (^)(NSURLSessionResponseDisposition))completionHandler
{
    if (self.shouldCancel && self.shouldCancel()) {
        completionHandler(NSURLSessionResponseCancel);
        return;
    }
    self.finalURL = response.URL ?: dataTask.originalRequest.URL;
    self.mimeType = response.MIMEType.lowercaseString ?: @"";
    if ([response isKindOfClass:[NSHTTPURLResponse class]]) {
        self.httpStatusCode = ((NSHTTPURLResponse *)response).statusCode;
    } else {
        self.httpStatusCode = 200;
    }

    if (self.httpStatusCode >= 400) {
        self.error = [NSError errorWithDomain:@"HTTP"
                                         code:self.httpStatusCode
                                     userInfo:@{NSLocalizedDescriptionKey: [NSString stringWithFormat:@"HTTP %ld", (long)self.httpStatusCode]}];
        completionHandler(NSURLSessionResponseCancel);
        return;
    }
    if ([self.mimeType containsString:@"html"]) {
        self.error = [NSError errorWithDomain:@"Aura.Download"
                                         code:2
                                     userInfo:@{NSLocalizedDescriptionKey: @"服务器未返回媒体文件"}];
        completionHandler(NSURLSessionResponseCancel);
        return;
    }

    // Detect if server actually returned an HLS playlist despite a non-.m3u8 URL
    if ([self.mimeType containsString:@"mpegurl"] || MRIsLikelyHlsURL(self.finalURL)) {
        self.isHlsResponse = YES;
        self.hlsProbeBuffer = [NSMutableData data];
        completionHandler(NSURLSessionResponseAllow);
        return;
    }

    BOOL append = (self.httpStatusCode == 206 && self.existingBytes > 0);
    long long expected = response.expectedContentLength;
    if (expected > 0) {
        self.totalBytes = append ? (self.existingBytes + expected) : expected;
    } else {
        self.totalBytes = 0;
    }
    self.downloadedBytes = append ? self.existingBytes : 0;

    NSFileManager *fm = [NSFileManager defaultManager];
    if (!append) {
        [fm removeItemAtURL:self.partURL error:nil];
        [fm createFileAtPath:self.partURL.path contents:nil attributes:nil];
    } else if (![fm fileExistsAtPath:self.partURL.path]) {
        [fm createFileAtPath:self.partURL.path contents:nil attributes:nil];
        self.downloadedBytes = 0;
    }

    NSError *openErr = nil;
    self.fileHandle = [NSFileHandle fileHandleForWritingToURL:self.partURL error:&openErr];
    if (!self.fileHandle) {
        self.error = openErr ?: [NSError errorWithDomain:@"Aura.Download" code:3 userInfo:@{NSLocalizedDescriptionKey: @"无法写入本地缓存文件"}];
        completionHandler(NSURLSessionResponseCancel);
        return;
    }
    if (append) {
        [self.fileHandle seekToEndOfFile];
    }
    if (self.onProgress) {
        self.onProgress(self.downloadedBytes, self.totalBytes);
    }
    completionHandler(NSURLSessionResponseAllow);
}

- (void)URLSession:(NSURLSession *)session dataTask:(NSURLSessionDataTask *)dataTask didReceiveData:(NSData *)data
{
    if (self.shouldCancel && self.shouldCancel()) {
        [dataTask cancel];
        return;
    }
    if (self.isHlsResponse) {
        [self.hlsProbeBuffer appendData:data];
        return;
    }
    if (self.downloadedBytes == 0 && data.length >= 7) {
        NSString *prefix = [[NSString alloc] initWithData:[data subdataWithRange:NSMakeRange(0, MIN((NSUInteger)16, data.length))]
                                                 encoding:NSUTF8StringEncoding];
        if ([prefix hasPrefix:@"#EXTM3U"]) {
            self.isHlsResponse = YES;
            [self closeHandle];
            [[NSFileManager defaultManager] removeItemAtURL:self.partURL error:nil];
            self.hlsProbeBuffer = [data mutableCopy];
            return;
        }
    }
    @try {
        [self.fileHandle writeData:data];
        self.downloadedBytes += (long long)data.length;
    } @catch (NSException *ex) {
        self.error = [NSError errorWithDomain:@"Aura.Download" code:4 userInfo:@{NSLocalizedDescriptionKey: @"写入磁盘失败"}];
        [dataTask cancel];
        return;
    }
    CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
    if (now - self.lastProgressEmit >= 0.2) {
        self.lastProgressEmit = now;
        if (self.onProgress) {
            self.onProgress(self.downloadedBytes, self.totalBytes);
        }
    }
}

- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task didCompleteWithError:(NSError *)error
{
    [self closeHandle];
    if (!self.error && error) {
        self.error = error;
    }
    if (self.onProgress && !self.isHlsResponse) {
        self.onProgress(self.downloadedBytes, self.totalBytes);
    }
    dispatch_semaphore_signal(self.doneSemaphore);
}

@end

// ==================== MREpisodeDownload ====================

@interface MREpisodeDownload ()
@property (nonatomic, copy) NSArray *identity;
@property (nonatomic, copy) NSString *folderName;
@property (nonatomic, strong) NSURL *folder;
@property (nonatomic, strong) NSMutableDictionary *record;
@property (nonatomic, strong) NSOperation *operation;
@property (nonatomic, strong) NSURLSession *session;
@property (nonatomic, strong) NSURLSession *directSession;
@property (nonatomic) MREpisodeDownloadState state;
@property (nonatomic) double progress;
@property (nonatomic) NSInteger completedSegments;
@property (nonatomic) NSInteger totalSegments;
@property (nonatomic) long long downloadedBytes;
@property (nonatomic) long long totalBytes;
@property (nonatomic) NSInteger retryAttempt;
@property (nonatomic, copy) NSString *errorMessage;
@property (atomic) BOOL pauseRequested;
@property (atomic) BOOL removeRequested;
@property (nonatomic) CFAbsoluteTime lastProgressNotifyTime;
@property (nonatomic) CFAbsoluteTime lastPersistTime;
@end

@implementation MREpisodeDownload

+ (NSMutableDictionary<NSArray *, MREpisodeDownload *> *)jobs
{
    static NSMutableDictionary *jobs;
    static dispatch_once_t once;
    dispatch_once(&once, ^{ jobs = [NSMutableDictionary dictionary]; });
    return jobs;
}

+ (NSOperationQueue *)downloadQueue
{
    static NSOperationQueue *queue;
    static dispatch_once_t once;
    dispatch_once(&once, ^{
        queue = [[NSOperationQueue alloc] init];
        queue.name = @"com.debugly.aura.downloadQueue";
        queue.maxConcurrentOperationCount = 2;
    });
    return queue;
}

+ (NSURL *)directory
{
    NSURL *support = [[NSFileManager defaultManager] URLsForDirectory:NSApplicationSupportDirectory inDomains:NSUserDomainMask].firstObject;
    return [support URLByAppendingPathComponent:@"AuraPlayer/Downloads" isDirectory:YES];
}

+ (NSArray *)identity:(NSDictionary *)episode
{
    if (!episode) return @[];
    NSArray *base = episode[@"id"];
    NSString *epURL = episode[@"episodeURL"] ?: @"";
    if ([base isKindOfClass:[NSArray class]]) {
        return [base arrayByAddingObject:epURL];
    }
    return @[epURL];
}

+ (NSDictionary *)recordForEpisode:(NSDictionary *)episode
{
    NSArray *identity = [self identity:episode];
    for (NSDictionary *row in [MRLibrary records:MRDownloads]) {
        if ([row[@"id"] isEqual:identity]) return row;
    }
    return nil;
}

+ (BOOL)isActive:(NSDictionary *)record
{
    if (!record[@"id"]) return NO;
    return [self jobs][record[@"id"]] != nil;
}

+ (NSString *)fileForRecord:(NSDictionary *)record
{
    if (!record[@"file"] || !record[@"folder"]) return nil;
    NSURL *file = [[[self directory] URLByAppendingPathComponent:record[@"folder"]] URLByAppendingPathComponent:record[@"file"]];
    return [[NSFileManager defaultManager] fileExistsAtPath:file.path] ? file.absoluteString : nil;
}

+ (NSString *)localURL:(NSDictionary *)episode
{
    NSDictionary *row = [self recordForEpisode:episode];
    return row ? [self fileForRecord:row] : nil;
}

+ (MREpisodeDownloadState)stateForRecord:(NSDictionary *)record
{
    if (!record) return MREpisodeDownloadStateFailed;
    if ([self fileForRecord:record]) {
        return MREpisodeDownloadStateCompleted;
    }
    MREpisodeDownload *job = [self jobs][record[@"id"]];
    if (job) {
        return job.state;
    }
    if (record[@"file"]) {
        // File was marked completed previously but missing on disk
        return MREpisodeDownloadStateFailed;
    }
    NSNumber *stateNum = record[@"state"];
    if (stateNum) {
        MREpisodeDownloadState persisted = (MREpisodeDownloadState)stateNum.integerValue;
        if (persisted == MREpisodeDownloadStateQueued || persisted == MREpisodeDownloadStateDownloading) {
            // App was quit while downloading -> treat cleanly as paused so user can resume
            return MREpisodeDownloadStatePaused;
        }
        return persisted;
    }
    NSString *subtitle = record[@"subtitle"];
    if ([subtitle isEqualToString:@"下载中…"] || [subtitle isEqualToString:@"已暂停"]) {
        return MREpisodeDownloadStatePaused;
    }
    return MREpisodeDownloadStateFailed;
}

+ (double)progressForRecord:(NSDictionary *)record
{
    if (!record) return 0.0;
    if ([self fileForRecord:record]) return 1.0;
    MREpisodeDownload *job = [self jobs][record[@"id"]];
    if (job) {
        return MAX(0.0, MIN(1.0, job.progress));
    }
    NSNumber *p = record[@"progress"];
    return p ? MAX(0.0, MIN(1.0, p.doubleValue)) : 0.0;
}

+ (NSString *)formatFileSize:(long long)bytes
{
    if (bytes <= 0) return @"0 B";
    if (bytes < 1024LL) return [NSString stringWithFormat:@"%lld B", bytes];
    double kb = bytes / 1024.0;
    if (kb < 1024.0) return [NSString stringWithFormat:@"%.1f KB", kb];
    double mb = kb / 1024.0;
    if (mb < 1024.0) return [NSString stringWithFormat:@"%.1f MB", mb];
    double gb = mb / 1024.0;
    return [NSString stringWithFormat:@"%.2f GB", gb];
}

+ (NSString *)statusTextForRecord:(NSDictionary *)record
{
    if (!record) return @"";
    MREpisodeDownloadState state = [self stateForRecord:record];
    MREpisodeDownload *job = [self jobs][record[@"id"]];

    double progress = job ? job.progress : [record[@"progress"] doubleValue];
    NSInteger doneSegs = job ? job.completedSegments : [record[@"completedSegments"] integerValue];
    NSInteger totalSegs = job ? job.totalSegments : [record[@"totalSegments"] integerValue];
    long long dlBytes = job ? job.downloadedBytes : [record[@"downloadedBytes"] longLongValue];
    long long totalBytes = job ? job.totalBytes : [record[@"totalBytes"] longLongValue];
    NSInteger retryAttempt = job ? job.retryAttempt : 0;
    NSString *errMsg = job ? job.errorMessage : (record[@"errorMessage"] ?: record[@"subtitle"]);

    int pct = (int)llround(MAX(0.0, MIN(1.0, progress)) * 100.0);

    switch (state) {
        case MREpisodeDownloadStateCompleted:
            if (dlBytes > 0) {
                return [NSString stringWithFormat:@"本地已缓存 · %@", [self formatFileSize:dlBytes]];
            }
            return @"本地已缓存";

        case MREpisodeDownloadStateQueued:
            return @"排队等待下载…";

        case MREpisodeDownloadStateDownloading:
            if (retryAttempt > 0 && errMsg.length > 0) {
                return errMsg;
            }
            if (totalSegs > 0) {
                return [NSString stringWithFormat:@"下载中 %d%% · %ld/%ld 分片 · %@",
                        pct, (long)doneSegs, (long)totalSegs, [self formatFileSize:dlBytes]];
            }
            if (totalBytes > 0) {
                return [NSString stringWithFormat:@"下载中 %d%% · %@ / %@",
                        pct, [self formatFileSize:dlBytes], [self formatFileSize:totalBytes]];
            }
            if (dlBytes > 0) {
                return [NSString stringWithFormat:@"下载中 · %@", [self formatFileSize:dlBytes]];
            }
            return @"正在准备下载…";

        case MREpisodeDownloadStatePaused:
            if (dlBytes > 0 || pct > 0) {
                return [NSString stringWithFormat:@"已暂停 · %d%% · %@", pct, [self formatFileSize:dlBytes]];
            }
            return @"已暂停";

        case MREpisodeDownloadStateFailed:
        default:
            if (record[@"file"] && ![self fileForRecord:record]) {
                return @"本地缓存文件已丢失";
            }
            return errMsg.length > 0 ? errMsg : @"下载失败";
    }
}

+ (void)start:(NSDictionary *)episode
{
    if (!episode) return;
    NSArray *identity = [self identity:episode];
    if ([self jobs][identity] || [self localURL:episode]) return;

    NSDictionary *existing = [self recordForEpisode:episode];
    if (existing) {
        [self resume:existing];
        return;
    }

    NSString *folderName = NSUUID.UUID.UUIDString;
    NSMutableDictionary *row = [@{
        @"id": identity,
        @"episode": episode,
        @"title": episode[@"subtitle"] ?: (episode[@"title"] ?: @"离线剧集"),
        @"site": episode[@"site"] ?: @"",
        @"subtitle": @"排队等待下载…",
        @"folder": folderName,
        @"state": @(MREpisodeDownloadStateQueued),
        @"progress": @(0.0),
        @"completedSegments": @(0),
        @"totalSegments": @(0),
        @"downloadedBytes": @(0LL),
        @"totalBytes": @(0LL),
        @"errorMessage": @"",
    } mutableCopy];
    [MRLibrary save:row section:MRDownloads];
    [self launchJobForRecord:row];
}

+ (void)resume:(NSDictionary *)record
{
    if (!record || !record[@"id"]) return;
    NSArray *identity = record[@"id"];
    if ([self jobs][identity] || [self fileForRecord:record]) return;

    NSMutableDictionary *row = [record mutableCopy];
    if (!row[@"folder"] || ![row[@"folder"] length]) {
        row[@"folder"] = NSUUID.UUID.UUIDString;
    }
    [row removeObjectForKey:@"file"];
    row[@"state"] = @(MREpisodeDownloadStateQueued);
    row[@"errorMessage"] = @"";
    row[@"subtitle"] = @"排队等待下载…";
    [MRLibrary updateInPlace:row section:MRDownloads];
    [self launchJobForRecord:row];
}

+ (void)pause:(NSDictionary *)record
{
    if (!record || !record[@"id"]) return;
    NSArray *identity = record[@"id"];
    MREpisodeDownload *job = [self jobs][identity];
    if (!job) return;

    job.pauseRequested = YES;
    job.state = MREpisodeDownloadStatePaused;
    [job.operation cancel];
    [job.session invalidateAndCancel];
    [job.directSession invalidateAndCancel];
    [[self jobs] removeObjectForKey:identity];

    [job syncRecordFields];
    job.record[@"state"] = @(MREpisodeDownloadStatePaused);
    job.record[@"errorMessage"] = @"";
    job.record[@"subtitle"] = [self statusTextForRecord:job.record];
    [MRLibrary updateInPlace:job.record section:MRDownloads];
}

+ (void)remove:(NSDictionary *)record
{
    if (!record || !record[@"id"]) return;
    NSArray *identity = record[@"id"];
    MREpisodeDownload *job = [self jobs][identity];
    if (job) {
        job.removeRequested = YES;
        [job.operation cancel];
        [job.session invalidateAndCancel];
        [job.directSession invalidateAndCancel];
        [[self jobs] removeObjectForKey:identity];
    }
    if (record[@"folder"]) {
        [[NSFileManager defaultManager] removeItemAtURL:[[self directory] URLByAppendingPathComponent:record[@"folder"]] error:nil];
    }
    [MRLibrary remove:identity section:MRDownloads];
}

+ (void)launchJobForRecord:(NSMutableDictionary *)row
{
    NSArray *identity = row[@"id"];
    MREpisodeDownload *job = [[self alloc] init];
    job.identity = identity;
    job.folderName = row[@"folder"];
    job.folder = [[self directory] URLByAppendingPathComponent:job.folderName isDirectory:YES];
    job.record = row;
    job.state = MREpisodeDownloadStateQueued;
    job.progress = [row[@"progress"] doubleValue];
    job.completedSegments = [row[@"completedSegments"] integerValue];
    job.totalSegments = [row[@"totalSegments"] integerValue];
    job.downloadedBytes = [row[@"downloadedBytes"] longLongValue];
    job.totalBytes = [row[@"totalBytes"] longLongValue];
    job.session = [NSURLSession sessionWithConfiguration:NSURLSessionConfiguration.ephemeralSessionConfiguration];
    [self jobs][identity] = job;

    __weak typeof(job) weakJob = job;
    NSBlockOperation *op = [NSBlockOperation blockOperationWithBlock:^{
        MREpisodeDownload *strongJob = weakJob;
        if (!strongJob) return;
        [strongJob executeTask];
    }];
    job.operation = op;
    [[self downloadQueue] addOperation:op];
}

// ==================== Execution Engine ====================

- (BOOL)isCancelledOrPaused
{
    return self.pauseRequested || self.removeRequested || self.operation.cancelled;
}

- (BOOL)sleepCancelable:(NSTimeInterval)seconds
{
    CFAbsoluteTime deadline = CFAbsoluteTimeGetCurrent() + seconds;
    while (CFAbsoluteTimeGetCurrent() < deadline) {
        if ([self isCancelledOrPaused]) return NO;
        NSTimeInterval remain = deadline - CFAbsoluteTimeGetCurrent();
        if (remain <= 0) break;
        [NSThread sleepForTimeInterval:MIN(0.15, remain)];
    }
    return ![self isCancelledOrPaused];
}

- (void)syncRecordFields
{
    self.record[@"state"] = @(self.state);
    self.record[@"progress"] = @(MAX(0.0, MIN(1.0, self.progress)));
    self.record[@"completedSegments"] = @(self.completedSegments);
    self.record[@"totalSegments"] = @(self.totalSegments);
    self.record[@"downloadedBytes"] = @(self.downloadedBytes);
    self.record[@"totalBytes"] = @(self.totalBytes);
    self.record[@"errorMessage"] = self.errorMessage ?: @"";
}

- (void)emitProgressForce:(BOOL)force persist:(BOOL)persist
{
    CFAbsoluteTime now = CFAbsoluteTimeGetCurrent();
    if (!force && (now - self.lastProgressNotifyTime) < 0.2) {
        return;
    }
    self.lastProgressNotifyTime = now;
    BOOL shouldPersist = persist || ((now - self.lastPersistTime) >= 3.0);
    if (shouldPersist) {
        self.lastPersistTime = now;
    }

    dispatch_async(dispatch_get_main_queue(), ^{
        if ([MREpisodeDownload jobs][self.identity] != self) return;
        [self syncRecordFields];
        self.record[@"subtitle"] = [MREpisodeDownload statusTextForRecord:self.record];
        if (shouldPersist) {
            // Persist silently without rebuilding the whole table
            NSMutableArray *rows = [[MRLibrary records:MRDownloads] mutableCopy];
            NSUInteger idx = [[rows valueForKey:@"id"] indexOfObject:self.identity];
            if (idx != NSNotFound) {
                rows[idx] = [self.record copy];
                [[NSUserDefaults standardUserDefaults] setObject:rows forKey:[@"Aura.Library." stringByAppendingString:MRDownloads]];
            }
        }
        [[NSNotificationCenter defaultCenter] postNotificationName:MREpisodeDownloadProgressNotification
                                                            object:self.identity];
    });
}

- (void)executeTask
{
    self.state = MREpisodeDownloadStateDownloading;
    self.retryAttempt = 0;
    self.errorMessage = @"";
    [self emitProgressForce:YES persist:NO];

    NSError *dirErr = nil;
    if (![[NSFileManager defaultManager] createDirectoryAtURL:self.folder
                                  withIntermediateDirectories:YES
                                                   attributes:nil
                                                        error:&dirErr]) {
        [self finishWithFile:nil error:dirErr];
        return;
    }

    NSString *rawURLString = self.record[@"episode"][@"episodeURL"];
    NSString *resolved = self.record[@"resolvedURL"];
    if (!resolved.length && rawURLString.length) {
        dispatch_semaphore_t resolveSem = dispatch_semaphore_create(0);
        __block NSString *resolvedResult = nil;
        [[MRTVBoxSourceManager sharedManager] resolvePlayableURL:rawURLString completion:^(NSString *url) {
            resolvedResult = url;
            dispatch_semaphore_signal(resolveSem);
        }];
        dispatch_semaphore_wait(resolveSem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)(20 * NSEC_PER_SEC)));
        resolved = resolvedResult.length ? resolvedResult : rawURLString;
        if (resolved.length) {
            dispatch_async(dispatch_get_main_queue(), ^{
                self.record[@"resolvedURL"] = resolved;
            });
        }
    }

    if ([self isCancelledOrPaused]) {
        [self.session finishTasksAndInvalidate];
        return;
    }

    NSURL *mediaURL = [NSURL URLWithString:resolved ?: @""];
    if (!mediaURL || ![@[@"http", @"https"] containsObject:mediaURL.scheme.lowercaseString]) {
        NSError *badURL = [NSError errorWithDomain:@"Aura.Download" code:1 userInfo:@{NSLocalizedDescriptionKey: @"无效的下载地址"}];
        [self finishWithFile:nil error:badURL];
        return;
    }

    NSString *finalLocalFile = nil;
    NSError *lastError = nil;
    const NSTimeInterval backoff[] = {2.0, 5.0};

    for (NSInteger attempt = 0; attempt <= kTaskMaxAutoRetries; attempt++) {
        if ([self isCancelledOrPaused]) break;

        if (attempt > 0) {
            self.retryAttempt = attempt;
            self.errorMessage = [NSString stringWithFormat:@"网络波动，第 %ld/%ld 次自动重试中…",
                                 (long)attempt, (long)kTaskMaxAutoRetries];
            [self emitProgressForce:YES persist:NO];
            NSTimeInterval delay = backoff[MIN(attempt - 1, 1)];
            if (![self sleepCancelable:delay]) break;
        }

        self.retryAttempt = 0;
        self.errorMessage = @"";
        NSError *runErr = nil;
        NSString *file = nil;

        if (MRIsLikelyHlsURL(mediaURL)) {
            file = [self downloadHlsFromURL:mediaURL preloadedManifest:nil error:&runErr];
        } else {
            file = [self downloadDirectOrUpgradeHlsFromURL:mediaURL error:&runErr];
        }

        if ([self isCancelledOrPaused]) break;
        if (file.length > 0) {
            finalLocalFile = file;
            lastError = nil;
            break;
        }
        lastError = runErr;
        if ([runErr.domain isEqualToString:@"HTTP"] && MRIsNonRetryableStatus(runErr.code)) {
            break;
        }
    }

    [self.session finishTasksAndInvalidate];
    if (self.directSession) {
        [self.directSession finishTasksAndInvalidate];
        self.directSession = nil;
    }

    if ([self isCancelledOrPaused]) {
        return;
    }
    [self finishWithFile:finalLocalFile error:lastError];
}

- (void)finishWithFile:(NSString *)localFile error:(NSError *)error
{
    long long diskSize = [self computeFolderSize];
    dispatch_async(dispatch_get_main_queue(), ^{
        self.operation = nil;
        if ([MREpisodeDownload jobs][self.identity] != self) return;
        [[MREpisodeDownload jobs] removeObjectForKey:self.identity];

        if (localFile.length > 0) {
            self.state = MREpisodeDownloadStateCompleted;
            self.progress = 1.0;
            self.retryAttempt = 0;
            self.errorMessage = @"";
            if (diskSize > 0) {
                self.downloadedBytes = diskSize;
                self.totalBytes = diskSize;
            }
            self.record[@"file"] = localFile;
        } else {
            self.state = MREpisodeDownloadStateFailed;
            self.retryAttempt = 0;
            self.errorMessage = error.localizedDescription ?: @"下载失败";
            [self.record removeObjectForKey:@"file"];
        }
        [self syncRecordFields];
        self.record[@"subtitle"] = [MREpisodeDownload statusTextForRecord:self.record];
        [MRLibrary updateInPlace:self.record section:MRDownloads];
    });
}

- (long long)computeFolderSize
{
    long long sum = 0;
    NSArray<NSURL *> *files = [[NSFileManager defaultManager] contentsOfDirectoryAtURL:self.folder
                                                            includingPropertiesForKeys:@[NSURLFileSizeKey]
                                                                               options:0
                                                                                 error:nil];
    for (NSURL *u in files) {
        NSNumber *size = nil;
        [u getResourceValue:&size forKey:NSURLFileSizeKey error:nil];
        sum += size.longLongValue;
    }
    return sum;
}

// ==================== Direct Stream (with HTTP Range Resume) ====================

- (NSString *)downloadDirectOrUpgradeHlsFromURL:(NSURL *)url error:(NSError **)error
{
    NSURL *partURL = [self.folder URLByAppendingPathComponent:@"media.part"];
    NSError *lastErr = nil;

    for (NSInteger attempt = 0; attempt < kDirectMaxRetries; attempt++) {
        if ([self isCancelledOrPaused]) return nil;
        if (attempt > 0 && ![self sleepCancelable:(1.0 * (1 << (attempt - 1)))]) return nil;

        long long existing = 0;
        NSDictionary *attrs = [[NSFileManager defaultManager] attributesOfItemAtPath:partURL.path error:nil];
        if (attrs) existing = [attrs[NSFileSize] longLongValue];

        MRDirectStreamRunner *runner = [[MRDirectStreamRunner alloc] init];
        runner.partURL = partURL;
        runner.existingBytes = existing;
        __weak typeof(self) weakSelf = self;
        runner.shouldCancel = ^BOOL{
            return [weakSelf isCancelledOrPaused];
        };
        runner.onProgress = ^(long long downloaded, long long total) {
            MREpisodeDownload *s = weakSelf;
            if (!s) return;
            s.downloadedBytes = downloaded;
            s.totalBytes = total;
            s.totalSegments = 0;
            s.completedSegments = 0;
            if (total > 0) {
                s.progress = MIN(0.99, (double)downloaded / (double)total);
            }
            [s emitProgressForce:NO persist:NO];
        };

        NSURLSession *ds = [NSURLSession sessionWithConfiguration:NSURLSessionConfiguration.ephemeralSessionConfiguration
                                                         delegate:runner
                                                    delegateQueue:nil];
        self.directSession = ds;
        [runner runWithSession:ds url:url];
        [ds finishTasksAndInvalidate];
        self.directSession = nil;

        if ([self isCancelledOrPaused]) return nil;

        if (runner.isHlsResponse) {
            NSString *manifest = [[NSString alloc] initWithData:runner.hlsProbeBuffer encoding:NSUTF8StringEncoding];
            return [self downloadHlsFromURL:(runner.finalURL ?: url) preloadedManifest:manifest error:error];
        }

        if (runner.httpStatusCode == 416 && existing > 0) {
            [[NSFileManager defaultManager] removeItemAtURL:partURL error:nil];
            continue;
        }
        if (runner.error) {
            lastErr = runner.error;
            if ([lastErr.domain isEqualToString:@"HTTP"] && MRIsNonRetryableStatus(lastErr.code)) {
                break;
            }
            continue;
        }
        if (runner.downloadedBytes <= 0) {
            lastErr = [NSError errorWithDomain:@"Aura.Download" code:5 userInfo:@{NSLocalizedDescriptionKey: @"下载内容为空"}];
            continue;
        }
        if (runner.totalBytes > 0 && runner.downloadedBytes < runner.totalBytes) {
            lastErr = [NSError errorWithDomain:@"Aura.Download" code:6 userInfo:@{NSLocalizedDescriptionKey: @"连接提前中断"}];
            continue;
        }

        NSString *ext = (runner.finalURL ?: url).pathExtension.lowercaseString;
        if (!ext.length || ext.length > 5) ext = @"mp4";
        NSString *finalName = [@"media." stringByAppendingString:ext];
        NSURL *finalURL = [self.folder URLByAppendingPathComponent:finalName];
        [[NSFileManager defaultManager] removeItemAtURL:finalURL error:nil];
        NSError *moveErr = nil;
        if (![[NSFileManager defaultManager] moveItemAtURL:partURL toURL:finalURL error:&moveErr]) {
            if (error) *error = moveErr;
            return nil;
        }
        self.downloadedBytes = runner.downloadedBytes;
        self.totalBytes = runner.downloadedBytes;
        self.progress = 1.0;
        return finalName;
    }

    if (error) *error = lastErr;
    return nil;
}

// ==================== HLS (.m3u8) Resumable Downloader ====================

- (NSData *)fetchDataSyncWithRetry:(NSURL *)url finalURL:(NSURL **)outFinalURL error:(NSError **)error
{
    NSError *lastErr = nil;
    for (NSInteger attempt = 0; attempt < kRequestMaxRetries; attempt++) {
        if ([self isCancelledOrPaused]) return nil;
        if (attempt > 0 && ![self sleepCancelable:(0.6 * (1 << (attempt - 1)))]) return nil;

        dispatch_semaphore_t sem = dispatch_semaphore_create(0);
        __block NSData *resultData = nil;
        __block NSURL *replyURL = nil;
        __block NSError *reqErr = nil;
        __block NSInteger statusCode = 0;

        NSURLSessionDataTask *task = [self.session dataTaskWithURL:url completionHandler:^(NSData *data, NSURLResponse *response, NSError *netErr) {
            resultData = data;
            replyURL = response.URL;
            reqErr = netErr;
            if ([response isKindOfClass:[NSHTTPURLResponse class]]) {
                statusCode = ((NSHTTPURLResponse *)response).statusCode;
            } else {
                statusCode = 200;
            }
            if (!reqErr && (statusCode < 200 || statusCode >= 300)) {
                reqErr = [NSError errorWithDomain:@"HTTP"
                                             code:statusCode
                                         userInfo:@{NSLocalizedDescriptionKey: [NSString stringWithFormat:@"HTTP %ld", (long)statusCode]}];
            }
            dispatch_semaphore_signal(sem);
        }];
        [task resume];
        dispatch_semaphore_wait(sem, DISPATCH_TIME_FOREVER);

        if ([self isCancelledOrPaused]) return nil;
        if (!reqErr && resultData.length > 0) {
            if (outFinalURL) *outFinalURL = replyURL ?: url;
            return resultData;
        }
        lastErr = reqErr ?: [NSError errorWithDomain:@"Aura.Download" code:7 userInfo:@{NSLocalizedDescriptionKey: @"空响应"}];
        if ([lastErr.domain isEqualToString:@"HTTP"] && MRIsNonRetryableStatus(lastErr.code)) {
            break;
        }
    }
    if (error) *error = lastErr;
    return nil;
}

- (NSString *)pickBestVariantInManifest:(NSString *)manifest baseURL:(NSURL *)baseURL
{
    if (![manifest containsString:@"#EXT-X-STREAM-INF:"]) return nil;
    NSArray<NSString *> *lines = [manifest componentsSeparatedByCharactersInSet:NSCharacterSet.newlineCharacterSet];
    NSString *bestURL = nil;
    long long bestBandwidth = -1;
    long long pendingBandwidth = -1;
    BOOL expectingURI = NO;

    for (NSString *raw in lines) {
        NSString *line = [raw stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet];
        if (!line.length) continue;
        if ([line hasPrefix:@"#EXT-X-STREAM-INF:"]) {
            expectingURI = YES;
            pendingBandwidth = 0;
            NSRange bwRange = [line rangeOfString:@"BANDWIDTH="];
            if (bwRange.location != NSNotFound) {
                pendingBandwidth = [[line substringFromIndex:NSMaxRange(bwRange)] longLongValue];
            }
            continue;
        }
        if (expectingURI && ![line hasPrefix:@"#"]) {
            expectingURI = NO;
            NSURL *u = [NSURL URLWithString:line relativeToURL:baseURL].absoluteURL;
            if (u && (!bestURL || pendingBandwidth > bestBandwidth)) {
                bestBandwidth = pendingBandwidth;
                bestURL = u.absoluteString;
            }
        }
    }
    return bestURL;
}

- (NSString *)downloadHlsFromURL:(NSURL *)playlistURL preloadedManifest:(NSString *)preloaded error:(NSError **)error
{
    NSURL *currentURL = playlistURL;
    NSString *manifest = preloaded;

    // Resolve nested master playlists up to 4 levels
    for (NSInteger depth = 0; depth < 4; depth++) {
        if ([self isCancelledOrPaused]) return nil;
        if (!manifest.length) {
            NSURL *finalURL = nil;
            NSData *data = [self fetchDataSyncWithRetry:currentURL finalURL:&finalURL error:error];
            if (!data) return nil;
            manifest = [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding];
            if (finalURL) currentURL = finalURL;
        }
        if ([manifest hasPrefix:@"\uFEFF"]) {
            manifest = [manifest substringFromIndex:1];
        }
        NSString *variant = [self pickBestVariantInManifest:manifest baseURL:currentURL];
        if (!variant.length) break;
        currentURL = [NSURL URLWithString:variant];
        manifest = nil;
    }

    if (!manifest.length || ![manifest containsString:@"#EXT"]) {
        if (error) *error = [NSError errorWithDomain:@"Aura.Download" code:8 userInfo:@{NSLocalizedDescriptionKey: @"M3U8 播放列表无效"}];
        return nil;
    }
    if (![manifest containsString:@"#EXT-X-ENDLIST"]) {
        if (error) *error = [NSError errorWithDomain:@"Aura.Download" code:9 userInfo:@{NSLocalizedDescriptionKey: @"暂不支持下载直播流"}];
        return nil;
    }

    NSRegularExpression *uriRegex = [NSRegularExpression regularExpressionWithPattern:@"\\bURI=\"([^\"]+)\"" options:0 error:nil];
    NSArray<NSString *> *rawLines = [manifest componentsSeparatedByCharactersInSet:NSCharacterSet.newlineCharacterSet];

    NSMutableArray<NSString *> *outputLines = [NSMutableArray array];
    // Each segment dict: @{@"url": NSURL, @"name": NSString}
    NSMutableArray<NSDictionary *> *segments = [NSMutableArray array];
    NSMutableDictionary<NSURL *, NSString *> *auxCache = [NSMutableDictionary dictionary];
    NSInteger segIdx = 0;

    for (NSString *raw in rawLines) {
        if ([self isCancelledOrPaused]) return nil;
        NSString *line = [raw stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet];
        if (!line.length) continue;
        if ([line hasPrefix:@"#EXT-X-I-FRAME-STREAM-INF:"]) continue;

        if (![line hasPrefix:@"#"]) {
            NSURL *segURL = [NSURL URLWithString:line relativeToURL:currentURL].absoluteURL;
            NSString *ext = segURL.pathExtension.lowercaseString;
            if (!ext.length || ext.length > 5) ext = @"ts";
            NSString *localName = [NSString stringWithFormat:@"seg_%05ld_%@.%@",
                                   (long)segIdx, MRShortSHA256(segURL.absoluteString), ext];
            segIdx++;
            [segments addObject:@{@"url": segURL, @"name": localName}];
            [outputLines addObject:localName];
        } else {
            NSTextCheckingResult *match = [uriRegex firstMatchInString:line options:0 range:NSMakeRange(0, line.length)];
            if (match) {
                NSRange range = [match rangeAtIndex:1];
                NSURL *auxURL = [NSURL URLWithString:[line substringWithRange:range] relativeToURL:currentURL].absoluteURL;
                NSString *localAux = auxCache[auxURL];
                if (!localAux) {
                    NSString *ext = auxURL.pathExtension.lowercaseString;
                    localAux = ext.length && ext.length <= 5
                        ? [NSString stringWithFormat:@"aux_%@.%@", MRShortSHA256(auxURL.absoluteString), ext]
                        : [NSString stringWithFormat:@"aux_%@.bin", MRShortSHA256(auxURL.absoluteString)];
                    NSURL *auxTarget = [self.folder URLByAppendingPathComponent:localAux];
                    NSDictionary *attrs = [[NSFileManager defaultManager] attributesOfItemAtPath:auxTarget.path error:nil];
                    if (!attrs || [attrs[NSFileSize] longLongValue] == 0) {
                        NSData *auxData = [self fetchDataSyncWithRetry:auxURL finalURL:nil error:error];
                        if (!auxData) return nil;
                        if (![auxData writeToURL:auxTarget atomically:YES]) {
                            if (error) *error = [NSError errorWithDomain:@"Aura.Download" code:10 userInfo:@{NSLocalizedDescriptionKey: @"无法保存 HLS 附属资源"}];
                            return nil;
                        }
                    }
                    auxCache[auxURL] = localAux;
                }
                line = [line stringByReplacingCharactersInRange:range withString:localAux];
            }
            [outputLines addObject:line];
        }
    }

    if (segments.count == 0) {
        if (error) *error = [NSError errorWithDomain:@"Aura.Download" code:11 userInfo:@{NSLocalizedDescriptionKey: @"未解析到可下载的视频分片"}];
        return nil;
    }

    // Pre-scan already cached segments for instant resume!
    NSFileManager *fm = [NSFileManager defaultManager];
    NSInteger totalSegs = (NSInteger)segments.count;
    NSInteger doneSegs = 0;
    long long dlBytes = 0;
    NSMutableIndexSet *pendingIndices = [NSMutableIndexSet indexSet];

    for (NSInteger i = 0; i < totalSegs; i++) {
        NSURL *segTarget = [self.folder URLByAppendingPathComponent:segments[i][@"name"]];
        NSDictionary *attrs = [fm attributesOfItemAtPath:segTarget.path error:nil];
        long long sz = attrs ? [attrs[NSFileSize] longLongValue] : 0;
        if (sz > 0) {
            doneSegs++;
            dlBytes += sz;
        } else {
            [pendingIndices addIndex:(NSUInteger)i];
        }
    }

    self.totalSegments = totalSegs;
    self.completedSegments = doneSegs;
    self.downloadedBytes = dlBytes;
    self.totalBytes = 0;
    self.progress = totalSegs > 0 ? MIN(0.99, (double)doneSegs / (double)totalSegs) : 0.0;
    [self emitProgressForce:YES persist:YES];

    // Download remaining segments with 3 concurrent workers for fast macOS throughput
    NSMutableArray<NSNumber *> *queue = [NSMutableArray arrayWithCapacity:pendingIndices.count];
    [pendingIndices enumerateIndexesUsingBlock:^(NSUInteger idx, BOOL *stop) {
        [queue addObject:@(idx)];
    }];

    __block NSUInteger cursor = 0;
    __block NSInteger atomicDone = doneSegs;
    __block long long atomicBytes = dlBytes;
    __block NSError *firstError = nil;
    NSLock *lock = [[NSLock alloc] init];

    NSInteger workers = MIN(3, MAX(1, (NSInteger)queue.count));
    dispatch_group_t group = dispatch_group_create();
    dispatch_queue_t workerQ = dispatch_get_global_queue(QOS_CLASS_UTILITY, 0);

    for (NSInteger w = 0; w < workers; w++) {
        dispatch_group_async(group, workerQ, ^{
            while (YES) {
                if ([self isCancelledOrPaused]) return;
                NSInteger segIndex = -1;
                [lock lock];
                if (!firstError && cursor < queue.count) {
                    segIndex = queue[cursor++].integerValue;
                }
                [lock unlock];
                if (segIndex < 0) return;

                NSDictionary *seg = segments[(NSUInteger)segIndex];
                NSError *segErr = nil;
                NSData *segData = [self fetchDataSyncWithRetry:seg[@"url"] finalURL:nil error:&segErr];
                if ([self isCancelledOrPaused]) return;
                if (!segData || segData.length == 0) {
                    [lock lock];
                    if (!firstError) {
                        firstError = segErr ?: [NSError errorWithDomain:@"Aura.Download" code:12 userInfo:@{NSLocalizedDescriptionKey: @"分片下载失败"}];
                    }
                    [lock unlock];
                    return;
                }

                NSURL *segTarget = [self.folder URLByAppendingPathComponent:seg[@"name"]];
                if (![segData writeToURL:segTarget atomically:YES]) {
                    [lock lock];
                    if (!firstError) {
                        firstError = [NSError errorWithDomain:@"Aura.Download" code:13 userInfo:@{NSLocalizedDescriptionKey: @"写入分片失败"}];
                    }
                    [lock unlock];
                    return;
                }

                [lock lock];
                atomicDone++;
                atomicBytes += (long long)segData.length;
                NSInteger curDone = atomicDone;
                long long curBytes = atomicBytes;
                [lock unlock];

                self.completedSegments = curDone;
                self.downloadedBytes = curBytes;
                self.progress = MIN(0.99, (double)curDone / (double)totalSegs);
                [self emitProgressForce:(curDone == totalSegs) persist:NO];
            }
        });
    }

    dispatch_group_wait(group, DISPATCH_TIME_FOREVER);

    if ([self isCancelledOrPaused]) return nil;
    if (firstError) {
        if (error) *error = firstError;
        return nil;
    }

    NSURL *indexURL = [self.folder URLByAppendingPathComponent:@"index.m3u8"];
    NSString *finalManifest = [outputLines componentsJoinedByString:@"\n"];
    if (![finalManifest writeToURL:indexURL atomically:YES encoding:NSUTF8StringEncoding error:error]) {
        return nil;
    }
    self.completedSegments = totalSegs;
    self.progress = 1.0;
    return @"index.m3u8";
}

@end
