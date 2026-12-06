#import <Foundation/Foundation.h>

extern NSString *const MRDownloads;
extern NSString *const MREpisodeDownloadProgressNotification;

typedef NS_ENUM(NSInteger, MREpisodeDownloadState) {
    MREpisodeDownloadStateQueued = 0,
    MREpisodeDownloadStateDownloading = 1,
    MREpisodeDownloadStatePaused = 2,
    MREpisodeDownloadStateCompleted = 3,
    MREpisodeDownloadStateFailed = 4,
};

@interface MREpisodeDownload : NSObject
+ (void)start:(NSDictionary *)episode;
+ (void)pause:(NSDictionary *)record;
+ (void)resume:(NSDictionary *)record;
+ (void)remove:(NSDictionary *)record;
+ (NSString *)localURL:(NSDictionary *)episode;
+ (NSDictionary *)recordForEpisode:(NSDictionary *)episode;
+ (MREpisodeDownloadState)stateForRecord:(NSDictionary *)record;
+ (double)progressForRecord:(NSDictionary *)record;
+ (NSString *)statusTextForRecord:(NSDictionary *)record;
+ (NSString *)formatFileSize:(long long)bytes;
+ (BOOL)isActive:(NSDictionary *)record;
@end
