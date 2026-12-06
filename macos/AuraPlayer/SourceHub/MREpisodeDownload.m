#import "MREpisodeDownload.h"
#import "MRLibrary.h"
#import "MRTVBoxSourceManager.h"

NSString *const MRDownloads = @"离线下载";

// Each operation owns one directory. The index publishes a relative file name only
// after all referenced resources have reached disk.
@interface MREpisodeDownload ()
@property (nonatomic, strong) NSURL *folder;
@property (nonatomic, strong) NSOperation *operation;
@property (nonatomic, strong) NSMutableDictionary<NSURL *, NSString *> *files;
@property (nonatomic, strong) NSURLSession *session;
@end

@implementation MREpisodeDownload
+ (NSMutableDictionary *)jobs
{
    static NSMutableDictionary *jobs;
    static dispatch_once_t once;
    dispatch_once(&once, ^{ jobs = [NSMutableDictionary dictionary]; });
    return jobs;
}
+ (NSURL *)directory
{
    NSURL *support = [[NSFileManager defaultManager] URLsForDirectory:NSApplicationSupportDirectory inDomains:NSUserDomainMask].firstObject;
    return [support URLByAppendingPathComponent:@"AuraPlayer/Downloads" isDirectory:YES];
}
+ (NSArray *)identity:(NSDictionary *)episode
{
    return [episode[@"id"] arrayByAddingObject:episode[@"episodeURL"]];
}
+ (BOOL)isActive:(NSDictionary *)record
{
    return [self jobs][record[@"id"]] != nil;
}
+ (NSString *)fileForRecord:(NSDictionary *)record
{
    if (!record[@"file"]) return nil;
    NSURL *file = [[[self directory] URLByAppendingPathComponent:record[@"folder"]] URLByAppendingPathComponent:record[@"file"]];
    return [[NSFileManager defaultManager] fileExistsAtPath:file.path] ? file.absoluteString : nil;
}
+ (NSString *)localURL:(NSDictionary *)episode
{
    NSArray *identity = [self identity:episode];
    for (NSDictionary *row in [MRLibrary records:MRDownloads]) {
        if ([row[@"id"] isEqual:identity]) return [self fileForRecord:row];
    }
    return nil;
}
+ (void)remove:(NSDictionary *)record
{
    MREpisodeDownload *job = [self jobs][record[@"id"]];
    [job.operation cancel];
    [job.session invalidateAndCancel];
    [[self jobs] removeObjectForKey:record[@"id"]];
    if (record[@"folder"]) [[NSFileManager defaultManager] removeItemAtURL:[[self directory] URLByAppendingPathComponent:record[@"folder"]] error:nil];
    [MRLibrary remove:record[@"id"] section:MRDownloads];
}

+ (void)start:(NSDictionary *)episode
{
    NSArray *identity = [self identity:episode];
    if ([self jobs][identity] || [self localURL:episode]) return;
    for (NSDictionary *old in [MRLibrary records:MRDownloads]) {
        if ([old[@"id"] isEqual:identity]) [self remove:old];
    }
    MREpisodeDownload *job = [[self alloc] init];
    NSString *folder = NSUUID.UUID.UUIDString;
    job.folder = [[self directory] URLByAppendingPathComponent:folder isDirectory:YES];
    job.files = [NSMutableDictionary dictionary];
    job.session = [NSURLSession sessionWithConfiguration:NSURLSessionConfiguration.ephemeralSessionConfiguration];
    [self jobs][identity] = job;
    NSMutableDictionary *row = [@{@"id":identity, @"episode":episode, @"title":episode[@"subtitle"],
                                  @"site":episode[@"site"], @"subtitle":@"下载中…", @"folder":folder} mutableCopy];
    [MRLibrary save:row section:MRDownloads];
    [[MRTVBoxSourceManager sharedManager] resolvePlayableURL:episode[@"episodeURL"] completion:^(NSString *resolved) {
        if ([self jobs][identity] != job) return;
        NSBlockOperation *operation = [NSBlockOperation blockOperationWithBlock:^{
            NSError *error = nil;
            NSString *file = nil;
            if ([[NSFileManager defaultManager] createDirectoryAtURL:job.folder withIntermediateDirectories:YES attributes:nil error:&error]) {
                file = [job cacheURL:[NSURL URLWithString:resolved] depth:0 error:&error];
            }
            [job.session finishTasksAndInvalidate];
            dispatch_async(dispatch_get_main_queue(), ^{
                job.operation = nil;
                if ([self jobs][identity] != job || !file) {
                    [[NSFileManager defaultManager] removeItemAtURL:job.folder error:nil];
                }
                if ([self jobs][identity] != job) return;
                [[self jobs] removeObjectForKey:identity];
                if (file) row[@"file"] = file;
                row[@"subtitle"] = file ? @"已下载" : (error.localizedDescription ?: @"下载失败");
                [MRLibrary save:row section:MRDownloads];
            });
        }];
        job.operation = operation;
        static NSOperationQueue *queue;
        static dispatch_once_t once;
        dispatch_once(&once, ^{ queue = [[NSOperationQueue alloc] init]; queue.maxConcurrentOperationCount = 2; });
        [queue addOperation:operation];
    }];
}

- (NSString *)fail:(NSString *)message error:(NSError **)error
{
    *error = [NSError errorWithDomain:@"Aura.Download" code:1 userInfo:@{NSLocalizedDescriptionKey:message}];
    return nil;
}

- (NSString *)cacheURL:(NSURL *)url depth:(NSUInteger)depth error:(NSError **)error
{
    if (self.operation.cancelled) return nil;
    if (![@[@"https", @"http"] containsObject:url.scheme.lowercaseString] || depth > 6)
        return [self fail:@"不支持的下载地址或嵌套播放列表" error:error];
    if (self.files[url]) return self.files[url];
    NSURL *target = [self.folder URLByAppendingPathComponent:NSUUID.UUID.UUIDString];
    __block NSError *failure;
    __block NSURLResponse *response;
    for (NSInteger attempt = 0; attempt < 3 && !self.operation.cancelled; attempt++) {
        dispatch_semaphore_t finished = dispatch_semaphore_create(0);
        NSURLSessionDownloadTask *task = [self.session downloadTaskWithURL:url completionHandler:^(NSURL *location, NSURLResponse *reply, NSError *networkError) {
            response = reply;
            failure = networkError;
            NSInteger status = [(NSHTTPURLResponse *)reply statusCode];
            if (!failure && (status < 200 || status >= 300))
                failure = [NSError errorWithDomain:@"HTTP" code:status userInfo:@{NSLocalizedDescriptionKey:[NSString stringWithFormat:@"HTTP %ld", (long)status]}];
            if (!failure) [[NSFileManager defaultManager] moveItemAtURL:location toURL:target error:&failure];
            dispatch_semaphore_signal(finished);
        }];
        [task resume];
        dispatch_semaphore_wait(finished, DISPATCH_TIME_FOREVER);
        if (!failure) break;
    }
    if (self.operation.cancelled || failure) { *error = failure; return nil; }
    NSFileHandle *reader = [NSFileHandle fileHandleForReadingAtPath:target.path];
    NSData *prefix = [reader readDataOfLength:16];
    [reader closeFile];
    NSString *start = [[NSString alloc] initWithData:prefix encoding:NSUTF8StringEncoding];
    if (!prefix.length || [response.MIMEType.lowercaseString containsString:@"html"])
        return [self fail:@"服务器未返回媒体文件" error:error];
    NSString *ext = response.URL.pathExtension.lowercaseString;
    if ([start hasPrefix:@"#EXTM3U"]) {
        NSString *manifest = [NSString stringWithContentsOfURL:target encoding:NSUTF8StringEncoding error:error];
        if (!manifest || ![self rewriteManifest:manifest url:response.URL target:target depth:depth error:error]) return nil;
        ext = @"m3u8";
    }
    NSURL *final = ext.length ? [target URLByAppendingPathExtension:ext] : target;
    if (![final isEqual:target] && ![[NSFileManager defaultManager] moveItemAtURL:target toURL:final error:error]) return nil;
    self.files[url] = final.lastPathComponent;
    return final.lastPathComponent;
}

- (BOOL)rewriteManifest:(NSString *)manifest url:(NSURL *)base target:(NSURL *)target depth:(NSUInteger)depth error:(NSError **)error
{
    if (![manifest containsString:@"#EXT-X-ENDLIST"] && ![manifest containsString:@"#EXT-X-STREAM-INF:"]) {
        [self fail:@"暂不支持下载直播流" error:error];
        return NO;
    }
    NSRegularExpression *uri = [NSRegularExpression regularExpressionWithPattern:@"\\bURI=\"([^\"]+)\"" options:0 error:nil];
    NSMutableArray *output = [NSMutableArray array];
    BOOL keptVariant = NO, skipVariant = NO;
    for (NSString *raw in [manifest componentsSeparatedByCharactersInSet:NSCharacterSet.newlineCharacterSet]) {
        NSString *line = [raw stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceCharacterSet];
        if (!line.length) continue;
        if ([line hasPrefix:@"#EXT-X-I-FRAME-STREAM-INF:"]) continue;
        if ([line hasPrefix:@"#EXT-X-STREAM-INF:"]) {
            skipVariant = keptVariant;
            keptVariant = YES;
            if (skipVariant) continue;
        }
        if (![line hasPrefix:@"#"]) {
            if (skipVariant) { skipVariant = NO; continue; }
            line = [self cacheURL:[NSURL URLWithString:line relativeToURL:base].absoluteURL depth:depth+1 error:error];
            if (!line) return NO;
        } else {
            NSTextCheckingResult *match = [uri firstMatchInString:line options:0 range:NSMakeRange(0, line.length)];
            if (match) {
                NSRange range = [match rangeAtIndex:1];
                NSURL *url = [NSURL URLWithString:[line substringWithRange:range] relativeToURL:base].absoluteURL;
                NSString *local = [self cacheURL:url depth:depth+1 error:error];
                if (!local) return NO;
                line = [line stringByReplacingCharactersInRange:range withString:local];
            }
        }
        [output addObject:line];
    }
    return [[output componentsJoinedByString:@"\n"] writeToURL:target atomically:YES encoding:NSUTF8StringEncoding error:error];
}
@end
