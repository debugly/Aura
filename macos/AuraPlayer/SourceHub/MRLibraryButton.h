#import <Cocoa/Cocoa.h>

@interface MRLibraryButton : NSButton
+ (instancetype)buttonWithTitle:(NSString *)title symbol:(NSString *)symbol target:(id)target action:(SEL)action;
- (void)setSymbol:(NSString *)symbol;
@property (nonatomic) BOOL emphasized;
@property (nonatomic, strong) NSColor *accentColor;
@end
