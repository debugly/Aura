#import <Cocoa/Cocoa.h>

@interface MRLibraryButton : NSButton
+ (instancetype)buttonWithTitle:(NSString *)title symbol:(NSString *)symbol target:(id)target action:(SEL)action;
@property (nonatomic) BOOL emphasized;
@end
