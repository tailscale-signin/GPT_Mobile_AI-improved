#include "NexusReview.h"

#include "Framework/Application/SlateApplication.h"
#include "Styling/CoreStyle.h"
#include "Styling/SlateBrush.h"
#include "Layout/Clipping.h"
#include "Rendering/DrawElementTypes.h"
#include "Rendering/DrawElements.h"
#include "Widgets/SLeafWidget.h"
#include "Widgets/Input/SButton.h"
#include "Widgets/Input/SSlider.h"
#include "Widgets/Layout/SBorder.h"
#include "Widgets/Layout/SBox.h"
#include "Widgets/Layout/SScaleBox.h"
#include "Widgets/Layout/SScrollBox.h"
#include "Widgets/SBoxPanel.h"
#include "Widgets/SWindow.h"
#include "Widgets/Text/STextBlock.h"

namespace NexusLink
{
namespace ReviewUI
{
static const FLinearColor Dark(0.010f, 0.014f, 0.023f);
static const FLinearColor Card(0.029f, 0.040f, 0.056f);
static const FLinearColor Mint(0.24f, 0.93f, 0.72f);
static const FLinearColor Muted(0.56f, 0.65f, 0.75f);
static const FLinearColor Amber(1.0f, 0.57f, 0.21f);

static TSharedRef<STextBlock> Label(const FString& Text, int32 Size, FLinearColor Color, bool bBold = false)
{
    return SNew(STextBlock)
        .Text(FText::FromString(Text))
        .AutoWrapText(true)
        .Font(FCoreStyle::GetDefaultFontStyle(bBold ? TEXT("Bold") : TEXT("Regular"), Size))
        .ColorAndOpacity(Color);
}

static TSharedRef<SBorder> Panel(const FLinearColor& Color, const TSharedRef<SWidget>& Child)
{
    return SNew(SBorder).BorderImage(FCoreStyle::Get().GetBrush("WhiteBrush"))
        .BorderBackgroundColor(Color).Padding(14.0f)[Child];
}

static TSharedRef<SButton> Button(const FString& Name, TFunction<void()> Click, bool bPrimary = false)
{
    return SNew(SButton).ContentPadding(FMargin(16, 9)).HAlign(HAlign_Center)
        .ButtonColorAndOpacity(bPrimary ? Mint : Card)
        .OnClicked_Lambda([Click]() { Click(); return FReply::Handled(); })
        [ Label(Name, 10, bPrimary ? Dark : FLinearColor::White, true) ];
}

class SSourcePreview final : public SLeafWidget
{
public:
    SLATE_BEGIN_ARGS(SSourcePreview) {}
        SLATE_ARGUMENT(TArray<FVector3f>, Points)
    SLATE_END_ARGS()

    void Construct(const FArguments& Args)
    {
        Points = Args._Points;
        FBox3f Bounds(ForceInit);
        for (const FVector3f& P : Points) Bounds += P;
        if (Bounds.IsValid)
        {
            const float Radius = FMath::Max(0.00001f, Bounds.GetExtent().Size());
            for (FVector3f& P : Points) P = (P - Bounds.GetCenter()) / Radius;
        }
    }

    void Orbit(float Fraction)
    {
        Yaw = Fraction * 2.0f * UE_PI;
        Invalidate(EInvalidateWidgetReason::Paint);
    }

    virtual FVector2D ComputeDesiredSize(float) const override { return FVector2D(360, 152); }

    virtual int32 OnPaint(const FPaintArgs&, const FGeometry& Geometry, const FSlateRect&,
        FSlateWindowElementList& Elements, int32 LayerId, const FWidgetStyle&, bool) const override
    {
        const FVector2f Half = FVector2f(Geometry.GetLocalSize()) * 0.5f;
        const float Radius = FMath::Min(Half.X, Half.Y) * 0.95f;
        const auto* Brush = FCoreStyle::Get().GetBrush("WhiteBrush");
        const float Sine = FMath::Sin(Yaw), Cosine = FMath::Cos(Yaw);
        for (const auto& Point : Points)
        {
            const float Depth = Point.Z * Cosine - Point.X * Sine;
            const float X = Point.X * Cosine + Point.Z * Sine;
            const float Y = 0.95f * Point.Y - 0.31f * Depth;
            const FVector2f Pixel = Half + Radius * FVector2f(X, -Y);
            const FLinearColor Tint = FLinearColor::LerpUsingHSV(FLinearColor(0.20f, 0.26f, 0.68f), Mint, 0.5f + Depth * 0.5f);
            FSlateDrawElement::MakeBox(Elements, LayerId, Geometry.ToPaintGeometry(
                FVector2f(2.6f, 2.6f), FSlateLayoutTransform(Pixel)), Brush, ESlateDrawEffect::None, Tint);
        }
        return LayerId;
    }

private:
    TArray<FVector3f> Points;
    float Yaw = 0.125f * 2.0f * UE_PI;
};

static TSharedRef<SWidget> GeometryPreview(const TArray<FVector3f>& Points)
{
    const auto Cloud = SNew(SSourcePreview).Points(Points);
    return Panel(Card, SNew(SVerticalBox)
        + SVerticalBox::Slot().AutoHeight()[Label(TEXT("SOURCE GEOMETRY    /    Local vertex sample"), 9, Mint, true)]
        + SVerticalBox::Slot().AutoHeight()[Cloud]
        + SVerticalBox::Slot().AutoHeight()
        [
            SNew(SHorizontalBox)
            + SHorizontalBox::Slot().AutoWidth().VAlign(VAlign_Center).Padding(0,0,12,0)[Label(TEXT("Orbit"), 9, Muted)]
            + SHorizontalBox::Slot().FillWidth(1.0f)
            [
                SNew(SSlider).Value(0.125f).SliderHandleColor(Mint)
                    .OnValueChanged_Lambda([Cloud](float Value) { Cloud->Orbit(Value); })
            ]
        ]
    );
}

// Draw both images into *the same* paint geometry. A changing width on a
// layout slot can rescale its child, moving the subject under the divider.
class SFrameComparison final : public SLeafWidget
{
public:
    SLATE_BEGIN_ARGS(SFrameComparison) {}
        SLATE_ARGUMENT(TSharedPtr<FStudioFrames>, Frames)
    SLATE_END_ARGS()

    void Construct(const FArguments& Args)
    {
        Frames = Args._Frames;
        Before.DrawAs = After.DrawAs = ESlateBrushDrawType::Image;
        Before.SetResourceObject(Frames->Get(true));
        After.SetResourceObject(Frames->Get(false));
    }

    virtual FVector2D ComputeDesiredSize(float) const override { return FVector2D(720, 405); }

    float GetSplit() const { return Split; }
    void SetSplit(float Value)
    {
        Split = FMath::Clamp(Value, 0.0f, 1.0f);
        Invalidate(EInvalidateWidgetReason::Paint);
    }

    virtual int32 OnPaint(const FPaintArgs&, const FGeometry& Geometry, const FSlateRect&,
        FSlateWindowElementList& Elements, int32 LayerId, const FWidgetStyle&, bool) const override
    {
        const FVector2f Size(Geometry.GetLocalSize());
        if (Size.X <= 0 || Size.Y <= 0) return LayerId;
        if (Split < 1.f)
            FSlateDrawElement::MakeBox(Elements, LayerId, Geometry.ToPaintGeometry(), &After, ESlateDrawEffect::None, FLinearColor::White);
        if (Split <= 0.f) return LayerId;
        const float Edge = Split * Size.X;
        const FSlateClippingZone Original(Geometry.ToPaintGeometry(FVector2f(Edge, Size.Y), FSlateLayoutTransform()));
        Elements.PushClip(Original);
        FSlateDrawElement::MakeBox(Elements, LayerId + 1, Geometry.ToPaintGeometry(), &Before, ESlateDrawEffect::None, FLinearColor::White);
        Elements.PopClip();
        if (Split >= 1.f) return LayerId + 1;
        FSlateDrawElement::MakeBox(Elements, LayerId + 2,
            Geometry.ToPaintGeometry(FVector2f(2, Size.Y), FSlateLayoutTransform(FVector2f(Edge - 1, 0))),
            FCoreStyle::Get().GetBrush("WhiteBrush"), ESlateDrawEffect::None, Mint);
        return LayerId + 2;
    }

private:
    TSharedPtr<FStudioFrames> Frames;
    FSlateBrush Before;
    FSlateBrush After;
    float Split = 0.5f;
};

static TSharedRef<SWidget> Comparison(const TSharedPtr<FStudioFrames>& Frames)
{
    const auto Compare = SNew(SFrameComparison).Frames(Frames);
    return SNew(SVerticalBox)
        + SVerticalBox::Slot().AutoHeight()
        [
            SNew(SScaleBox).Stretch(EStretch::ScaleToFit)[Compare]
        ]
        + SVerticalBox::Slot().AutoHeight().Padding(0, 8)
        [
            SNew(SSlider).Value_Lambda([Compare]() { return Compare->GetSplit(); })
            .OnValueChanged_Lambda([Compare](float Split) { Compare->SetSplit(Split); })
            .SliderHandleColor(Mint).ToolTipText(FText::FromString(TEXT("Drag to compare the original scene and the result")))
        ]
        + SVerticalBox::Slot().AutoHeight()
        [
            SNew(SHorizontalBox)
            + SHorizontalBox::Slot().AutoWidth()[Button(TEXT("Original"), [Compare]() { Compare->SetSplit(1); })]
            + SHorizontalBox::Slot().AutoWidth().Padding(6, 0)[Button(TEXT("Compare"), [Compare]() { Compare->SetSplit(0.5f); })]
            + SHorizontalBox::Slot().AutoWidth()[Button(TEXT("Result"), [Compare]() { Compare->SetSplit(0); })]
            + SHorizontalBox::Slot().VAlign(VAlign_Center).HAlign(HAlign_Right)[Label(TEXT("Locked 35 mm   /   0 EV   /   1280 × 720"), 9, Muted)]
        ];
}
}

void FReviewWindow::Show(const FReviewState& State, TFunction<void(EReviewAction)> Act)
{
    using namespace ReviewUI;
    if (!FSlateApplication::IsInitialized()) return;
    TSharedPtr<SWindow> WindowPtr = Window.Pin();
    const bool bCreate = !WindowPtr.IsValid();
    if (bCreate)
    {
        WindowPtr = SNew(SWindow).Title(FText::FromString(TEXT("Nexus Link   /   3D Studio")))
            .ClientSize(FVector2D(788, State.bPending ? 780 : 820))
            .MinWidth(550).MinHeight(430).SupportsMaximize(true);
        Window = WindowPtr;
    }
    WindowPtr->SetOnWindowClosed(FOnWindowClosed::CreateLambda([Act](const TSharedRef<SWindow>&)
    {
        Act(EReviewAction::Close);
    }));

    const FLinearColor Accent = State.bError ? Amber : Mint;
    const auto Rows = SNew(SVerticalBox);
    for (const auto& Row : State.Rows)
    {
        Rows->AddSlot().AutoHeight().Padding(4, 5)
        [
            SNew(SHorizontalBox)
            + SHorizontalBox::Slot().FillWidth(0.28f)[ Label(Row.Key, 10, Muted) ]
            + SHorizontalBox::Slot().FillWidth(0.72f)[ Label(Row.Value, 10, FLinearColor::White, true) ]
        ];
    }
    const auto Body = SNew(SScrollBox);
    if (State.Preview.Num() >= 3)
    {
        Body->AddSlot().Padding(0, 4, 0, 12)[GeometryPreview(State.Preview)];
    }
    if (State.Frames && State.Frames->Get(true) && State.Frames->Get(false))
    {
        Body->AddSlot().Padding(0, 4, 0, 12)[Comparison(State.Frames)];
    }
    if (!State.Report.IsEmpty())
    {
        Body->AddSlot().Padding(0, 0, 0, 10)[Panel(Card, Label(State.Report, 11, Accent))];
    }
    Body->AddSlot()[Panel(Card, Rows)];
    Body->AddSlot().Padding(4, 12)[ Label(State.Details, 10, Muted) ];

    const auto Actions = SNew(SHorizontalBox);
    auto Add = [Actions, Act](const FString& Title, EReviewAction Action, bool bPrimary)
    {
        Actions->AddSlot().AutoWidth().Padding(5, 0)[ReviewUI::Button(Title, [Act, Action]() { Act(Action); }, bPrimary)];
    };
    if (State.bPending)
    {
        const double Deadline = State.Deadline;
        Actions->AddSlot().AutoWidth().VAlign(VAlign_Center).Padding(0, 0, 14, 0)
        [
            SNew(STextBlock).Font(FCoreStyle::GetDefaultFontStyle(TEXT("Bold"), 10)).ColorAndOpacity(Muted)
                .Text_Lambda([Deadline]()
                {
                    const int32 Remaining = FMath::Max(0, FMath::CeilToInt(static_cast<float>(Deadline - FPlatformTime::Seconds())));
                    return FText::FromString(FString::Printf(TEXT("Review expires in %02d:%02d"), Remaining / 60, Remaining % 60));
                })
        ];
        Add(TEXT("Decline"), EReviewAction::Decline, false);
        Add(TEXT("Allow once"), EReviewAction::Approve, true);
    }
    else
    {
        Add(State.bBusy ? TEXT("Hide") : TEXT("Close"), EReviewAction::Close, false);
        if (State.bUndo) Add(TEXT("Undo placement"), EReviewAction::Undo, false);
        if (State.bSave) Add(TEXT("Review save"), EReviewAction::Save, true);
    }

    WindowPtr->SetContent(Panel(Dark,
        SNew(SVerticalBox)
        + SVerticalBox::Slot().AutoHeight().Padding(4, 3)
        [
            SNew(SHorizontalBox)
            + SHorizontalBox::Slot().FillWidth(0.65f)[Label(State.Project, 11, FLinearColor::White, true)]
            + SHorizontalBox::Slot().FillWidth(0.35f).HAlign(HAlign_Right)[Label(TEXT("NEXUS LINK    /    UE 5.9"), 9, Mint, true)]
        ]
        + SVerticalBox::Slot().AutoHeight().Padding(4, 16, 4, 2)[Label(State.Status, 10, Accent, true)]
        + SVerticalBox::Slot().AutoHeight().Padding(4, 2, 4, 14)[Label(State.Heading, 19, FLinearColor::White, true)]
        + SVerticalBox::Slot().FillHeight(1.0f)[Body]
        + SVerticalBox::Slot().AutoHeight().HAlign(HAlign_Right).Padding(0, 14, 0, 0)[Actions]
    ));
    if (bCreate) FSlateApplication::Get().AddWindow(WindowPtr.ToSharedRef());
}

void FReviewWindow::Close()
{
    if (const auto WindowPtr = Window.Pin())
    {
        WindowPtr->SetOnWindowClosed(FOnWindowClosed());
        WindowPtr->RequestDestroyWindow();
    }
    Window.Reset();
}
}
