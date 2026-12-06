#import <Foundation/Foundation.h>

extern NSString *const MRDownloads;

@interface MREpisodeDownload : NSObject
+ (void)start:(NSDictionary *)episode;
+ (void)remove:(NSDictionary *)record;
+ (NSString *)localURL:(NSDictionary *)episode;
+ (BOOL)isActive:(NSDictionary *)record;
@end
