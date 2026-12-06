#import <Cocoa/Cocoa.h>
#import "MRTVBoxModels.h"

extern NSString *const MRFavorites;
extern NSString *const MRHistory;
extern NSString *const MRLibraryChanged;

@interface MRLibrary : NSObject
+ (NSDictionary *)recordForVod:(MRTVBoxVodItem *)vod site:(MRTVBoxSite *)site;
+ (NSArray<NSDictionary *> *)records:(NSString *)section;
+ (BOOL)contains:(NSArray *)identity section:(NSString *)section;
+ (void)save:(NSDictionary *)record section:(NSString *)section;
+ (void)updateInPlace:(NSDictionary *)record section:(NSString *)section;
+ (void)remove:(NSArray *)identity section:(NSString *)section;
@end

@interface MRLibraryController : NSViewController
@property (nonatomic, copy) void (^onOpen)(NSString *section, NSDictionary *record);
@end
